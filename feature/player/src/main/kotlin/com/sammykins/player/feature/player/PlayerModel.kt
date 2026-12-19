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
import com.sammykins.player.playback.LanguagePreferences
import com.sammykins.player.playback.Original
import com.sammykins.player.playback.OriginalPlayback
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.playback.PlaybackState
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

/** One original per player entry. Drain the last bookmark after navigation removes its view. */
internal class PlayerModel(
    context: Context,
    original: Original,
    startMs: Long,
    serverId: String,
    title: Title,
    server: PlexServer?,
    output: PlaybackOutput,
    /** False for an extra, which always plays from its start and tells neither this box nor Plex where it stopped. */
    private val keepsPlace: Boolean = true,
    streamPart: MediaPart? = null,
    private val jellyfin: JellyfinPlayback? = null,
    private val sender: ((CastMedia) -> CastPlayback?)? = null,
    qualities: List<CastQuality> = emptyList(),
) : ViewModel() {
    var replacement by mutableStateOf<Located.Found?>(null)
        private set
    private val playingTitle get() = replacement?.details?.title ?: initialTitle
    private val initialTitle = title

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
    )

    private val bookmarks = Channel<Bookmark>(Channel.UNLIMITED)
    private var savedFinalPosition = false
    private var played = false

    private val writer =
        CoroutineScope(Dispatchers.IO).launch {
            if (jellyfin != null) {
                var started = false
                var last = startMs
                for (point in bookmarks) {
                    last = point.position
                    runCatching {
                        if (!started) {
                            jellyfin.start(last)
                            started = true
                        } else {
                            jellyfin.progress(last, point.send)
                        }
                    }
                }
                if (started) runCatching { jellyfin.stop(last) }
                return@launch
            }
            val app = context.applicationContext
            val journal = PlaybackProgress(app, serverId)
            val session = UUID.randomUUID().toString()
            // A slow Plex reply must not hold up the next checkpoint or the last pause on exit.
            bookmarks
                .consumeAsFlow()
                .onEach { (position, _, title, at) ->
                    journal.checkpoint(title.id, position, title.durationMs, at, title.guid)
                }.filter { it.send }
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
                if (jellyfin != null && it == PlaybackState.Playing) {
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
    fun bookmark(position: Long) = record(position, send = true)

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
        val title = playingTitle
        if ((keepsPlace || played) &&
            title.durationMs > 0
        ) {
            bookmarks.trySend(Bookmark(position.coerceIn(0, title.durationMs), send, title))
        }
    }

    override fun onCleared() {
        saveFinalPosition()
        cast?.close?.invoke()
        bookmarks.close()
        engine.close()
    }
}
