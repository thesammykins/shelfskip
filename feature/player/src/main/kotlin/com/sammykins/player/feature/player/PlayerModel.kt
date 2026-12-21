package com.sammykins.player.feature.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sammykins.player.jellyfin.JellyfinPlayback
import com.sammykins.player.model.Marker
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.playback.LanguagePreferences
import com.sammykins.player.playback.Original
import com.sammykins.player.playback.OriginalPlayback
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.playback.PlaybackState
import com.sammykins.player.playback.PlaybackTrack
import com.sammykins.player.playback.ShowTrackPreferences
import com.sammykins.player.plex.Located
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.util.UUID
import kotlin.time.Duration.Companion.minutes

private const val CHECKPOINT_MS = 10_000L

internal sealed interface SleepTimer {
    data object Off : SleepTimer

    data object EndOfTitle : SleepTimer

    data class Minutes(
        val count: Int,
    ) : SleepTimer {
        init {
            require(count > 0)
        }
    }
}

/** One title per player entry. Drain the last bookmark after navigation removes its view. */
internal class PlayerModel(
    context: Context,
    original: Original,
    startMs: Long,
    serverId: String,
    title: Title,
    private val server: PlexServer?,
    output: PlaybackOutput,
    /** False for an extra, which always plays from its start and tells neither this box nor Plex where it stopped. */
    private val keepsPlace: Boolean = true,
    streamPart: MediaPart? = null,
    private val jellyfin: JellyfinPlayback? = null,
    private val sender: ((CastMedia) -> CastPlayback?)? = null,
    qualities: List<CastQuality> = emptyList(),
    streamDetails: TitleDetails? = null,
) : ViewModel() {
    var replacement by mutableStateOf<Located.Found?>(null)
        private set
    private val playingTitle get() = replacement?.details?.title ?: initialTitle
    private val initialTitle = title
    private var sources = streamDetails?.let { StreamSources(it, server, jellyfin) }
    private var reporting = jellyfin
    private var conversion: Closeable? = null
    private var convertedAudio: PlaybackTrack? = null
    var quality by mutableStateOf(streamPart?.let { StreamQuality(it) })
        private set
    var choices by mutableStateOf(emptyList<StreamQuality>())
        private set
    var switching by mutableStateOf(false)
        private set
    var switchFailed by mutableStateOf(false)
        private set

    private fun selectedAudio() =
        convertedAudio ?: engine.tracks.singleOrNull { it.selected && it.mime?.startsWith("audio/") == true }

    suspend fun loadQualities() {
        val files = sources ?: return
        val current = quality ?: return
        if (switching) return
        val audio = selectedAudio()
        val subtitle = engine.tracks.singleOrNull { it.selected && it.mime?.startsWith("audio/") != true }
        val available = withContext(Dispatchers.IO) { files.choices(current, audio, subtitle) }
        if (!switching && current == quality) choices = available
    }

    fun switchQuality(next: StreamQuality) {
        val files = sources ?: return
        if (switching || next !in choices || quality == next || savedFinalPosition) return
        val audio = selectedAudio()
        val start = positionMs
        switching = true
        switchFailed = false
        viewModelScope.launch {
            var candidate: OpenStream? = null
            var committed = false
            try {
                withContext(Dispatchers.IO) { candidate = files.open(next, audio, start) }
                val opened = requireNotNull(candidate)
                if (savedFinalPosition || sources !== files || selectedAudio() != audio ||
                    (cast?.state ?: CastState.Local) != CastState.Local || state.value == PlaybackState.Ended ||
                    positionMs >= (next.part.durationMs ?: playingTitle.durationMs)
                ) {
                    return@launch
                }
                if (!engine.switchStream(opened.stream, audio)) return@launch
                committed = true
                conversion?.close()
                conversion = opened.conversion
                reporting = opened.session
                convertedAudio = audio.takeIf { next.limit != null }
                if (quality?.part?.id != next.part.id) {
                    val title = files.details.owner(next.part)
                    replacement = Located.Found(files.details.copy(title = title), next.part)
                    skippedMarkers.clear()
                    if (sender != null) {
                        cast?.close?.invoke()
                        cast =
                            castFor(
                                server?.castQualities(files.details, next.part)
                                    ?: requireNotNull(jellyfin).server.castQualities(files.details, next.part),
                            )
                    }
                }
                quality = next
                record(positionMs, !engine.playWhenReady)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // The current stream remains authoritative until the candidate has rendered.
            } finally {
                if (!committed) candidate?.conversion?.close()
                switchFailed = !committed
                switching = false
            }
        }
    }

    private fun recover(
        server: PlexServer,
        part: MediaPart,
    ) {
        val position = engine.positionMs
        viewModelScope.launch {
            val found =
                try {
                    val title = playingTitle
                    server.locate(title.id, part.id, part.key, part.rendition, title.guid) as? Located.Found
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            if (found == null || (position >= found.details.title.durationMs && position > 0)) {
                engine.unavailable()
            } else {
                replacement = found
                conversion?.close()
                conversion = null
                convertedAudio = null
                sources = StreamSources(found.details, server, null)
                quality = StreamQuality(found.part)
                choices = emptyList()
                skippedMarkers.clear()
                val stream = server.stream(found.part)
                cast?.close?.invoke()
                engine.reopen(stream, position)
                cast = castFor(server.castQualities(found.details, found.part))
            }
        }
    }

    private val languages = LanguagePreferences(context, serverId).defaults
    val subtitleLanguage = languages.subtitles
    val engine =
        OriginalPlayback(
            context,
            original,
            startMs,
            output,
            onMissing =
                if (server != null &&
                    streamPart != null
                ) {
                    ({ recover(server, replacement?.part ?: streamPart) })
                } else {
                    null
                },
            languages = languages,
            showTracks = if (keepsPlace || jellyfin != null) ShowTrackPreferences(context, serverId, title) else null,
        )
    val state = engine.state
    var cast by mutableStateOf(castFor(qualities))
        private set
    val positionMs get() = (cast?.state as? CastState.Remote)?.positionMs ?: engine.positionMs

    private fun castFor(qualities: List<CastQuality>): CastPlayback? {
        val title = playingTitle
        if (qualities.isEmpty() || title.durationMs <= 0) return null
        return sender?.invoke(CastMedia(qualities, title.name, title.durationMs, engine, ::bookmark))
    }

    var touchLocked by mutableStateOf(false)
    private val timer = MutableStateFlow<SleepTimer>(SleepTimer.Off)
    val sleepTimer = timer.asStateFlow()
    private var alarm: Job? = null

    // These belong to the playback entry, not the composition or the current marker window.
    val skippedMarkers = mutableSetOf<Marker>()
    var nextCancelled by mutableStateOf(false)
    var finalCreditsSkipped by mutableStateOf(false)
    var countdownRemainingMs: Long? = null

    // The player entry survives rotation and PiP. Leaving the title cancels its alarm.
    fun setSleepTimer(value: SleepTimer) {
        alarm?.cancel()
        timer.value = value
        if (value is SleepTimer.Minutes) {
            alarm =
                viewModelScope.launch {
                    delay(value.count.minutes)
                    val output = cast
                    if (output?.state is CastState.Remote) output.play(false) else engine.pause()
                    timer.value = SleepTimer.Off
                }
        }
    }

    /** Positions to journal in order; `send` also offers them to Plex. Unbounded so a pause is never dropped. */
    private data class Bookmark(
        val position: Long,
        val send: Boolean,
        val title: Title,
        val at: Long = System.currentTimeMillis(),
        val session: JellyfinPlayback? = null,
    )

    private val bookmarks = Channel<Bookmark>(Channel.UNLIMITED)
    private var savedFinalPosition = false
    private var played = false

    private val writer =
        CoroutineScope(Dispatchers.IO).launch {
            val journal = PlaybackProgress(context.applicationContext, serverId)
            val points =
                bookmarks.consumeAsFlow().onEach { (position, _, item, at) ->
                    journal.checkpoint(
                        item.id,
                        position,
                        item.durationMs,
                        at,
                        item.guid,
                        if (jellyfin != null) item.playCount else null,
                        item.completionMs,
                    )
                }
            if (jellyfin != null) {
                var active: JellyfinPlayback? = null
                val delivered = mutableMapOf<String, Boolean>()
                var last = startMs

                fun stopActive() {
                    val current = active ?: return
                    delivered[requireNotNull(current.part.titleId)] = runCatching { current.stop(last) }.isSuccess
                    active = null
                }
                points.buffer(Channel.UNLIMITED).collect { point ->
                    last = point.position
                    val target = requireNotNull(point.session)
                    if (active !== target) {
                        stopActive()
                        delivered[point.title.id] = false
                        runCatching { target.start(last, point.send) }.onSuccess { active = target }
                    } else {
                        runCatching { target.progress(last, point.send) }
                    }
                }
                stopActive()
                delivered.forEach { (id, sent) -> journal.endSession(id, sent) }
                if (journal.unsent().any { it in delivered }) bookmarkRetries.tryEmit(Unit)
                return@launch
            }
            val session = UUID.randomUUID().toString()
            // A slow Plex reply must not hold up the next checkpoint or the last pause on exit.
            points
                .filter { it.send }
                .buffer(Channel.UNLIMITED)
                .collect {
                    server?.sync(journal, it.title.id, session, it.at)
                    if (it.title.id in journal.unsent()) bookmarkRetries.tryEmit(Unit)
                }
        }

    init {
        // A killed process sends no pause, so the journal keeps the place to within one interval.
        viewModelScope.launch {
            state.collectLatest {
                if (jellyfin != null && it == PlaybackState.Playing && !switching) {
                    played = true
                    record(engine.positionMs, false)
                }
                while (it == PlaybackState.Playing) {
                    delay(CHECKPOINT_MS)
                    record(engine.positionMs, send = false)
                }
            }
        }
    }

    /** Journals [position] and sends it to Plex. Call on a pause, a stop or the end. */
    fun bookmark(position: Long) {
        val remote = cast?.state as? CastState.Remote
        if (remote?.stream?.session != null) played = true
        record(position, send = jellyfin == null || remote?.playing != true)
    }

    fun seek(position: Long) {
        val paused = state.value == PlaybackState.Paused
        engine.seekTo(position)
        if (jellyfin != null) record(position, send = paused)
    }

    /** A dismissed PiP task is stopped, so navigation may not clear this model until it resumes. */
    fun saveFinalPosition() {
        if (savedFinalPosition) return
        savedFinalPosition = true
        bookmark(positionMs)
        if (jellyfin != null) bookmarks.close()
    }

    suspend fun finishJellyfin() {
        saveFinalPosition()
        writer.join()
    }

    private fun record(
        position: Long,
        send: Boolean,
    ) {
        val session = (cast?.state as? CastState.Remote)?.stream?.session ?: reporting
        val title = session?.let { sources?.details?.owner(it.part) } ?: playingTitle
        if ((keepsPlace || played) &&
            title.durationMs > 0
        ) {
            bookmarks.trySend(Bookmark(position.coerceIn(0, title.durationMs), send, title, session = session))
        }
    }

    override fun onCleared() {
        saveFinalPosition()
        cast?.close?.invoke()
        bookmarks.close()
        engine.close()
        conversion?.close()
    }
}
