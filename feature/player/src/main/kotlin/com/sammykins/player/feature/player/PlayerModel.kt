package com.sammykins.player.feature.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sammykins.player.jellyfin.JellyfinPlayback
import com.sammykins.player.jellyfin.JellyfinTracks
import com.sammykins.player.model.ConversionPermission
import com.sammykins.player.model.ConversionRule
import com.sammykins.player.model.Marker
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.StreamConversion
import com.sammykins.player.model.StreamLimit
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.playback.LanguagePreferences
import com.sammykins.player.playback.Original
import com.sammykins.player.playback.OriginalPlayback
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.playback.PlaybackState
import com.sammykins.player.playback.PlaybackTrack
import com.sammykins.player.playback.Rebuffer
import com.sammykins.player.playback.ShowTrackPreferences
import com.sammykins.player.playback.incompatibleOriginal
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
import java.io.IOException
import java.util.UUID
import kotlin.time.Duration.Companion.minutes

private const val CHECKPOINT_MS = 10_000L

/** Navigation retains the entry across locks, including the lock that prompted the choice. */
class ScreenOffPlayback(
    private val read: () -> Boolean?,
    val save: suspend (Boolean) -> Unit,
) {
    val enabled get() = read()
}

internal sealed interface SleepTimer {
    data object Off : SleepTimer

    data object EndOfTitle : SleepTimer

    data class Minutes(
        val count: Int,
    ) : SleepTimer
}

// About five minutes, as for an original file.
private const val RESTART_TRIES = 60
private const val RESTART_WAIT_MS = 5_000L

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
    streamDetails: TitleDetails? = null,
    conversionSettings: StreamConversion? = null,
    remoteControlled: Boolean = false,
    private val syncPlay: SyncPlayModel? = null,
    findSubtitles: Boolean = false,
) : ViewModel() {
    /** The film waits on its first picture while the viewer looks for subtitles. */
    var choosingSubtitles by mutableStateOf(findSubtitles)
        private set

    var replacement by mutableStateOf<Located.Found?>(null)
        private set
    private val playingTitle get() = replacement?.details?.title ?: initialTitle
    private val initialTitle = title
    private val legacyPlexDownload =
        original is Original.Download && title.completionMs == null && !serverId.startsWith("jellyfin_")
    private var sources = streamDetails?.let { StreamSources(it, server, jellyfin) }
    private var reporting = jellyfin
    private var receiverFinished = false
    private var conversion: Closeable? = null
    private var convertedAudio: PlaybackTrack? = null
    private val automation = conversionSettings?.let(::StreamAutomation)
    private var measured: Rebuffer.Measurement? = null
    private var standby: Pair<ConversionOffer, OpenStream>? = null
    private var interruptions = 0
    val provider = if (jellyfin != null) "Jellyfin" else "Plex"
    var qualityNotice by mutableStateOf<QualityNotice?>(null)
        private set
    var conversionOffer by mutableStateOf<ConversionOffer?>(null)
        private set
    var conversionReason by mutableStateOf<ConversionReason?>(null)
        private set
    var savingConsent by mutableStateOf(false)
        private set
    var consentSaveFailed by mutableStateOf(false)
        private set
    var quality by mutableStateOf(streamPart?.let { StreamQuality(it) })
        private set
    var choices by mutableStateOf(emptyList<StreamQuality>())
        private set
    var switching by mutableStateOf(false)
        private set
    var switchFailed by mutableStateOf(false)
        private set
    var originalStatus by mutableStateOf<Int?>(null)
        private set

    // A conversion's stereo track cannot identify the original surround track.
    private fun selectedAudio() =
        if (quality?.profile != null) {
            convertedAudio
        } else {
            engine.tracks.singleOrNull { it.selected && it.audio }
        }

    private fun selectedSubtitle() = engine.tracks.singleOrNull { it.selected && !it.audio }

    private fun announce(notice: QualityNotice) {
        qualityNotice = notice
        viewModelScope.launch {
            delay(5000L)
            if (qualityNotice === notice) qualityNotice = null
        }
    }

    fun conversionBlock(): String? {
        val part = quality?.part ?: return null
        if (quality?.profile != null || automation == null) return null
        val subtitle = selectedSubtitle()
        return when {
            part.is3D || engine.stereoLayout != null -> {
                "Conversion isn’t available for 3D video."
            }

            subtitle != null && subtitle.onlineId == null &&
                (subtitle.sidecarId == null || part.rest.isNotEmpty()) -> {
                "Converting would remove your selected subtitles."
            }

            part.audioId(selectedAudio()) == null -> {
                "The player couldn’t match the audio track for conversion."
            }

            else -> {
                null
            }
        }
    }

    suspend fun loadQualities() {
        val files = sources ?: return
        val current = quality ?: return
        if (switching) return
        val audio = selectedAudio()
        val subtitle = selectedSubtitle()
        var unavailable: Int? = null
        val available = withContext(Dispatchers.IO) { files.choices(current, audio, subtitle) { unavailable = it } }
        if (!switching && current == quality && audio == selectedAudio() && subtitle == selectedSubtitle()) {
            choices = available
            if (!switchFailed) originalStatus = unavailable
        }
    }

    fun switchQuality(next: StreamQuality) {
        if (switching || (next != quality && next !in choices)) return
        automation?.finish()
        discardStandby()
        conversionOffer = null
        qualityNotice = null
        if (next == quality) conversionReason = null
        switch(next, null)
    }

    // A quality switch needs a video frame to commit. Don't start one with the video track disabled.
    private val local get() = !listening && !savedFinalPosition && (cast?.state ?: CastState.Local) == CastState.Local

    private fun sameSelection(offer: ConversionOffer) =
        local && quality?.part == offer.quality.part && engine.stereoLayout == null &&
            offer.audio == selectedAudio() && offer.subtitle == selectedSubtitle()

    private fun applicable(offer: ConversionOffer) =
        sameSelection(offer) && offer.stillApplies(state.value, engine.stall)

    private fun discardStandby() {
        interruptions++
        standby?.second?.conversion?.close()
        standby = null
    }

    private suspend fun observePlayback(playback: PlaybackState) {
        if (playback != PlaybackState.Playing && playback != PlaybackState.Loading) discardStandby()
        // A second stall can begin while the viewer answers or while the server prepares the stream.
        val loadingOriginal = playback == PlaybackState.Loading && local && quality?.profile == null
        // An unreachable server is not a slow one. Don't offer a conversion for it.
        val measurement = if (loadingOriginal && !engine.reconnecting.value) engine.measureRebuffer() else null
        measured = measurement.takeUnless { engine.reconnecting.value }
        considerConversion()
    }

    private fun considerConversion() {
        val policy = automation ?: return
        val playback = state.value
        if (conversionOffer?.reason is ConversionReason.SlowStream &&
            (playback == PlaybackState.Playing || playback == PlaybackState.Loading || playback == PlaybackState.Paused)
        ) {
            return
        }
        conversionOffer = null
        val current = quality ?: return
        if (!local || switching || savingConsent || current.profile != null) return
        val measurement = measured?.takeIf { playback == PlaybackState.Loading && it.stall === engine.stall }
        if (measurement == null && playback.incompatibleOriginal == null) return
        measured = null
        val prepared = standby
        if (prepared != null && measurement != null) {
            val (previous, stream) = prepared
            val reason = ConversionReason.SlowStream(measurement, requireNotNull(previous.quality.part.averageKbps))
            val limit = previous.quality.profile
            if (!sameSelection(previous) || limit !is StreamLimit || !reason.fits(limit)) {
                discardStandby()
                return
            }
            standby = null
            val fresh = ConversionOffer(previous.quality, reason, previous.audio, previous.subtitle, ask = false)
            switch(fresh.quality, fresh, stream)
            return
        }
        val offer =
            policy.consider(
                current,
                playback,
                measurement,
                selectedAudio(),
                selectedSubtitle(),
                engine.stereoLayout != null,
            )
                ?: return
        if (offer.ask) {
            conversionOffer = offer
        } else if (policy.take(offer, true)) {
            switch(offer.quality, offer)
        }
    }

    fun answerConversion(
        offer: ConversionOffer,
        allow: Boolean?,
        remember: suspend (ConversionRule, ConversionPermission) -> Unit,
    ) {
        val policy = automation ?: return
        if (conversionOffer !== offer) return
        conversionOffer = null
        if (allow == null || !sameSelection(offer) ||
            (offer.reason is ConversionReason.Incompatible && !applicable(offer))
        ) {
            policy.take(offer, false)
            return
        }
        consentSaveFailed = false
        savingConsent = true
        viewModelScope.launch {
            try {
                remember(offer.reason.rule, if (allow) ConversionPermission.On else ConversionPermission.Off)
            } catch (_: IOException) {
                policy.take(offer, false)
                consentSaveFailed = true
                announce(QualityNotice("Couldn’t save your choice", "Original is still selected."))
                return@launch
            } finally {
                savingConsent = false
            }
            if (policy.take(offer, allow, active = applicable(offer))) {
                switch(offer.quality, offer)
            } else if (allow) {
                considerConversion()
            }
        }
    }

    // Probe in the background. A slow or refused request must not hold the controls or stop HLS.
    private suspend fun watchForOriginal(reason: ConversionReason.SlowStream) {
        val policy = automation ?: return
        val files = sources ?: return
        val current = quality ?: return
        val original = StreamQuality(current.part)
        val duration = current.part.durationMs ?: playingTitle.durationMs

        fun ready() =
            policy.returnDelayMs != null && local && !switching && sources === files &&
                conversionReason === reason && state.value == PlaybackState.Playing && engine.stereoLayout == null &&
                duration - positionMs > 30_000 && engine.canReturnToOriginal(reason.originalKbps)

        while (true) {
            delay(policy.returnDelayMs ?: return)
            if (!ready()) continue
            val audio = selectedAudio() ?: continue
            val subtitle = selectedSubtitle()
            val position = positionMs
            val candidate =
                try {
                    withContext(Dispatchers.IO) { files.open(original, audio, position) }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    if (ready()) {
                        originalStatus = (error as? OriginalUnavailable)?.status
                        switchFailed = true
                        policy.deferReturn()
                    }
                    continue
                }
            if (!ready() || audio != selectedAudio() || subtitle != selectedSubtitle()) continue
            // Only one actual handback. A failed render rolls back without another decoder loop.
            policy.finish()
            switch(original, null, candidate)
            return
        }
    }

    private fun switch(
        next: StreamQuality,
        automatic: ConversionOffer?,
        restored: OpenStream? = null,
    ) {
        val files = sources ?: return
        if (switching || quality == next || !local || (automatic != null && !applicable(automatic))) return
        val audio = selectedAudio()
        val subtitle = selectedSubtitle()
        if (next.profile != null &&
            (engine.stereoLayout != null || next.part.conversionAudio(audio, subtitle) == null)
        ) {
            return
        }
        val start = positionMs
        val beforeOpen = interruptions
        switching = true
        switchFailed = false
        originalStatus = null
        viewModelScope.launch {
            var candidate = restored
            var committed = false
            var stale = false
            try {
                if (restored == null) withContext(Dispatchers.IO) { candidate = files.open(next, audio, start) }
                val opened = requireNotNull(candidate)
                // A brief recovery can beat the manifest. Reuse this one attempt only on a freshly measured stall.
                if (automatic?.reason is ConversionReason.SlowStream && sameSelection(automatic) &&
                    beforeOpen == interruptions && engine.playWhenReady && sources === files &&
                    (
                        state.value == PlaybackState.Playing ||
                            (engine.stall != null && engine.stall !== automatic.reason.measured.stall)
                    )
                ) {
                    standby = automatic to opened
                    candidate = null
                    stale = true
                    viewModelScope.launch {
                        delay(30_000L)
                        if (standby?.second === opened) discardStandby()
                    }
                    return@launch
                }
                if (!local || sources !== files || selectedAudio() != audio || selectedSubtitle() != subtitle ||
                    (automatic != null && !applicable(automatic)) ||
                    (next.profile != null && engine.stereoLayout != null) ||
                    state.value == PlaybackState.Ended ||
                    positionMs >= (next.part.durationMs ?: playingTitle.durationMs)
                ) {
                    stale = true
                    return@launch
                }
                if (!engine.switchStream(opened.stream, audio)) return@launch
                committed = true
                conversion?.close()
                conversion = opened.conversion
                reporting = opened.session
                convertedAudio = audio.takeIf { next.profile != null }
                val changedPart = quality?.part?.id != next.part.id
                quality = next
                if (changedPart) {
                    val title = files.details.owner(next.part)
                    replacement = Located.Found(files.details.copy(title = title), next.part)
                    skippedMarkers.clear()
                    cast?.close?.invoke()
                    cast = castForTitle()
                }
                conversionReason = automatic?.reason
                if (automatic != null) {
                    announce(QualityNotice(next.output, automatic.reason.description))
                    if (automatic.reason is ConversionReason.SlowStream) {
                        viewModelScope.launch { watchForOriginal(automatic.reason) }
                    }
                } else if (restored != null) {
                    announce(QualityNotice("Back to Original", "The stream can keep up again."))
                }
                if (jellyfin != null && state.value == PlaybackState.Playing) played = true
                record(positionMs, !engine.playWhenReady)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: OriginalUnavailable) {
                originalStatus = error.status
            } catch (_: Exception) {
                // The current stream remains authoritative until the candidate has rendered.
            } finally {
                if (!committed) candidate?.conversion?.close()
                switchFailed = !committed && !stale
                if (switchFailed && automatic != null) {
                    announce(QualityNotice("Couldn’t switch quality", "Original is still selected."))
                }
                switching = false
                if (listening) engine.audioOnly(true)
                if (standby != null) considerConversion()
            }
        }
    }

    /** Opens the same conversion again where it stopped, waiting while the server finishes starting. */
    private fun restartConversion() {
        val files = sources
        val current = quality?.takeIf { it.profile != null }
        if (files == null || current == null) return engine.lost()
        val position = engine.positionMs
        viewModelScope.launch {
            repeat(RESTART_TRIES) {
                try {
                    val opened = withContext(Dispatchers.IO) { files.open(current, convertedAudio, position) }
                    if (quality != current || sources !== files) {
                        opened.conversion?.close()
                        return@launch
                    }
                    conversion?.close()
                    conversion = opened.conversion
                    reporting = opened.session
                    engine.reopen(opened.stream, engine.positionMs)
                    return@launch
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    delay(RESTART_WAIT_MS)
                }
            }
            engine.lost()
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
                conversionReason = null
                choices = emptyList()
                skippedMarkers.clear()
                val stream = server.stream(found.part)
                cast?.close?.invoke()
                engine.reopen(stream, position)
                cast = castForTitle()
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
            autoplay = remoteControlled,
            onMissing =
                if (server != null &&
                    streamPart != null
                ) {
                    ({ recover(server, replacement?.part ?: streamPart) })
                } else {
                    null
                },
            onSessionLost = ::restartConversion,
            languages = languages,
            showTracks = if (keepsPlace || jellyfin != null) ShowTrackPreferences(context, serverId, title) else null,
        )
    val state = engine.state
    private val receiverChoices = mutableListOf<CastQuality>()
    var cast by mutableStateOf(castForTitle())
        private set
    val positionMs get() = (cast?.state as? CastState.Remote)?.positionMs ?: engine.positionMs

    /** A search or failed handoff leaves playback here. Reject callbacks as soon as a receiver takes over. */
    fun controlsLocal(): Boolean {
        val playback = state.value
        if (savedFinalPosition || playback == PlaybackState.Ended || playback is PlaybackState.Failed ||
            playback == PlaybackState.CannotShowHdrCorrectly
        ) {
            return false
        }
        val output = cast?.state ?: CastState.Local
        return output == CastState.Local || output is CastState.Choosing || output is CastState.Failure
    }

    var listening by mutableStateOf(false)
        private set
    var askOnReturn by mutableStateOf(false)
        private set

    fun startWindow() {
        if (listening) {
            listening = false
            engine.audioOnly(false)
        }
        engine.startLocal(play = !choosingSubtitles && syncPlay == null)
    }

    fun playWithSubtitles() {
        choosingSubtitles = false
        engine.play()
    }

    fun stopWindow(
        pinned: Boolean,
        displayAsleep: Boolean,
        preference: Boolean?,
        /** Android is replacing the window, for example after a text size change, and starts the new one at once. */
        rebuilding: Boolean,
    ) {
        val output = cast
        if (!pinned &&
            (output?.state is CastState.Choosing || output?.state is CastState.Connecting)
        ) {
            output.leave(false)
        }
        if (displayAsleep && controlsLocal()) {
            if (pinned || (engine.playWhenReady && preference == true)) {
                listening = true
                if (!switching) engine.audioOnly(true)
                return
            }
            if (engine.playWhenReady && preference == null) askOnReturn = true
        }
        if (pinned || rebuilding) return
        engine.stopLocal()
        bookmark(positionMs)
    }

    fun answerScreenOff(
        enabled: Boolean,
        save: suspend (Boolean) -> Unit,
    ) {
        askOnReturn = false
        viewModelScope.launch {
            try {
                save(enabled)
            } catch (_: IOException) {
                announce(QualityNotice("Couldn’t save your choice", "Try again in Settings → Playback."))
            }
        }
    }

    // Both senders share this list. Refresh only for a new picker, never during a retry or quality change.
    fun prepareCast() {
        val details = sources?.details ?: return
        val part = quality?.part ?: return
        val audio = selectedAudio()
        val subtitle = selectedSubtitle()
        val options =
            server?.castQualities(details, part, audio, subtitle)
                ?: requireNotNull(jellyfin).server.castQualities(details, part, audio, subtitle)
        receiverChoices.clear()
        receiverChoices.addAll(options)
    }

    private fun castForTitle(): CastPlayback? {
        val title = playingTitle
        if (sender == null || sources == null || title.durationMs <= 0) return null
        prepareCast()
        if (receiverChoices.isEmpty()) return null
        return sender.invoke(
            CastMedia(receiverChoices, title.name, title.durationMs, engine, ::bookmark, ::finishOnReceiver),
        )
    }

    private fun finishOnReceiver(stream: CastStream) {
        // The picker is local again, but the receiver owns the final Jellyfin report.
        reporting = stream.session
        receiverFinished = true
        if (reporting != null) played = true
        engine.finishOnReceiver(playingTitle.durationMs)
        saveFinalPosition()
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

    /** Where the film was when the countdown began. Going back before it starts a new one. */
    var countdownFromMs = 0L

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
        val tracks: JellyfinTracks? = null,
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
                        runCatching { target.start(last, point.send, point.tracks) }.onSuccess { active = target }
                    } else {
                        runCatching { target.progress(last, point.send, point.tracks) }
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
        if (automation != null && sources != null) {
            viewModelScope.launch { state.collectLatest(::observePlayback) }
        }
        // A killed process sends no pause, so the journal keeps the place to within one interval.
        viewModelScope.launch {
            state.collectLatest {
                if (it == PlaybackState.Playing) choosingSubtitles = false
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
        // Looking for subtitles isn't watching.
        if (choosingSubtitles) return
        val remote = cast?.state as? CastState.Remote
        if (remote?.stream?.session != null) played = true
        record(position, send = jellyfin == null || remote?.playing != true)
    }

    fun seek(position: Long) {
        if (syncPlay != null) {
            syncPlay.seek(position)
            return
        }
        discardStandby()
        val paused = state.value == PlaybackState.Paused
        engine.seekTo(position)
        if (jellyfin != null) record(position, send = paused)
    }

    fun play(playing: Boolean) {
        if (syncPlay != null) {
            syncPlay.play(playing)
        } else if (playing) {
            engine.play()
        } else {
            engine.pause()
        }
    }

    /** Counts the seeks the player's own controls didn't make. */
    var outsideSeeks by mutableIntStateOf(0)
        private set

    /** For a notification, picture-in-picture and the Quest remote. The screen follows these through [outsideSeeks]. */
    fun seekFromOutside(position: Long) {
        seek(position)
        outsideSeeks++
    }

    /** A dismissed PiP task is stopped, so navigation may not clear this model until it resumes. */
    fun saveFinalPosition() {
        if (savedFinalPosition) return
        discardStandby()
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
        val remote = (cast?.state as? CastState.Remote)?.stream?.session
        val session = remote ?: reporting
        val title = session?.let { sources?.details?.owner(it.part) } ?: playingTitle
        if ((keepsPlace || played) &&
            title.durationMs > 0
        ) {
            // The last sample can precede Plex's duration. Only the player's end event proves a finish.
            val ended = legacyPlexDownload && state.value == PlaybackState.Ended
            val tracks =
                if (remote != null || receiverFinished) {
                    // This device's selection doesn't change what the receiver plays.
                    session?.tracks
                } else {
                    session?.part?.reported(engine.tracks, selectedAudio(), selectedSubtitle())?.let {
                        // A conversion has one sound track. Its subtitles are still drawn here.
                        JellyfinTracks(session.tracks?.audio ?: it.audio, it.subtitle)
                    }
                }
            val place = if (ended) title.durationMs else position.coerceIn(0, title.durationMs)
            bookmarks.trySend(Bookmark(place, send, title, session = session, tracks = tracks))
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
