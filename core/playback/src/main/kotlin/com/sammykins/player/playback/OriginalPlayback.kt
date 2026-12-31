package com.sammykins.player.playback

import android.content.Context
import android.graphics.Rect
import android.net.Uri
import android.util.Log
import android.util.Size
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.text.Subtitle
import androidx.media3.extractor.text.subrip.SubripParser
import androidx.media3.extractor.text.webvtt.WebvttParser
import androidx.media3.ui.compose.state.rememberCuesState
import com.sammykins.player.diagnostics.Area
import com.sammykins.player.diagnostics.Diagnostics
import com.sammykins.player.diagnostics.Field
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.Sidecar
import com.sammykins.player.model.StereoLayout
import com.sammykins.player.model.SubtitleSource
import com.sammykins.player.model.TrackRoles
import com.sammykins.player.model.TrackSignature
import com.sammykins.player.model.VideoFormat
import com.sammykins.player.playback.PlaybackState.Failed.Recovery
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.DecoderManager
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.DecoderMode
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.withFfmpegSubtitles
import io.github.anilbeesetti.nextlib.media3ext.renderer.subtitleDelayMilliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.HttpUrl
import java.io.File
import java.io.IOException

sealed interface Original {
    val roles: Map<TrackSignature, TrackRoles>
    val originalLanguage: String?
    val subtitles: List<SubtitleSource>
    val video: VideoFormat?

    /** Whether the server lists a sound track. False when the file is silent or nobody recorded it. */
    val hasAudio: Boolean

    class Stream(
        val url: HttpUrl,
        val calls: Call.Factory,
        override val roles: Map<TrackSignature, TrackRoles> = emptyMap(),
        override val subtitles: List<SubtitleSource> = emptyList(),
        override val video: VideoFormat? = null,
        override val originalLanguage: String? = null,
        val converted: Boolean = false,
        override val hasAudio: Boolean = false,
        val durationMs: Long = 0,
        /** The files after this one in a split film. Each has its own [durationMs] and subtitles. */
        val rest: List<Stream> = emptyList(),
    ) : Original

    class Download(
        val file: File,
        override val roles: Map<TrackSignature, TrackRoles> = emptyMap(),
        override val subtitles: List<SubtitleSource> = emptyList(),
        override val video: VideoFormat? = null,
        val stereoHint: StereoLayout? = null,
        override val originalLanguage: String? = null,
        override val hasAudio: Boolean = false,
    ) : Original
}

private enum class PlaybackSource { Stream, Download }

private enum class RangeName {
    Sdr,
    Hdr10,
    Hlg,
    DolbyVision,
    ;

    companion object {
        fun of(range: DynamicRange) =
            when (range) {
                DynamicRange.Sdr -> Sdr
                DynamicRange.Hdr10 -> Hdr10
                DynamicRange.Hlg -> Hlg
                is DynamicRange.DolbyVision -> DolbyVision
            }
    }
}

enum class Incompatibility { Video, Audio, Decoder, Container, Hdr }

sealed interface PlaybackState {
    data object Loading : PlaybackState

    data object Playing : PlaybackState

    data object Paused : PlaybackState

    data object Ended : PlaybackState

    data object CannotShowHdrCorrectly : PlaybackState

    data class Failed(
        val reason: String,
        val recovery: Recovery,
        val incompatibility: Incompatibility? = null,
    ) : PlaybackState {
        enum class Recovery { None, RetryOriginal, ChooseVersion, MissingOriginal }
    }
}

val PlaybackState.incompatibleOriginal: Incompatibility?
    get() =
        when (this) {
            PlaybackState.CannotShowHdrCorrectly -> Incompatibility.Hdr
            is PlaybackState.Failed -> incompatibility
            else -> null
        }

data class PlaybackTrack(
    val group: Int,
    val index: Int,
    val mime: String?,
    val language: String?,
    /** The track's name in the file, such as "SDH" or "Commentary", when it has one. */
    val label: String?,
    val selected: Boolean,
    val channels: Int? = null,
    val commentary: Boolean = false,
    val forced: Boolean = false,
    val sdh: Boolean = false,
    val onlineId: Long? = null,
    val sidecarId: Long? = null,
) {
    val audio get() = mime?.startsWith("audio/") == true
}

private val SERVER_AWAY = 502..504

/** Refusals and outages, where asking for a new conversion would not help. */
private val KEEPS_SESSION = setOf(401, 403) + SERVER_AWAY

/** Owns one playback timeline. All commands run on the main thread. */
@OptIn(UnstableApi::class)
class OriginalPlayback(
    context: Context,
    original: Original,
    startMs: Long = 0,
    private val output: PlaybackOutput = PlaybackOutput(),
    private val showTracks: ShowTrackPreferences? = null,
    languages: LanguageDefaults = LanguageDefaults(),
    autoplay: Boolean = true,
    private val liveBuffer: LiveBuffer? = null,
    private val live: Boolean = false,
    private var onMissing: (() -> Unit)? = null,
    /** The server forgot this conversion, usually because it restarted. Open a new one, or call [lost]. */
    private val onSessionLost: (() -> Unit)? = null,
) : AutoCloseable {
    private val appContext = context.applicationContext
    private var online by mutableStateOf<Pair<PlaybackTrack, Subtitle>?>(null)
    private val preferences = showTracks?.applyTo(languages) ?: languages
    private val selector = LanguageSelector(context, preferences, original, showTracks)
    private val decoders = DecoderManager()
    private var triedSoftware = false
    private val renderers = OutputRenderers(context, output)
    internal val player =
        ExoPlayer
            .Builder(context, renderers.setDecoderManager(decoders))
            .setTrackSelector(selector)
            .setLoadControl(loadControl())
            .setAudioAttributes(AudioAttributes.Builder().setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), false)
            .setVideoChangeFrameRateStrategy(
                if (android.os.Build.VERSION.SDK_INT < 31) {
                    C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
                } else {
                    C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
                },
            ).build()
    private val current = MutableStateFlow<PlaybackState>(PlaybackState.Loading)
    val state = current.asStateFlow()
    private val away = MutableStateFlow(false)

    /** The server stopped answering and requests are being retried. */
    val reconnecting = away.asStateFlow()
    private var everRendered = false
    private var sessionRestarting = false

    /** A successful reply ends the outage. */
    private val answered =
        object : TransferListener {
            override fun onTransferStart(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
            ) {
                away.value = false
            }

            override fun onTransferInitializing(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
            ) = Unit

            override fun onBytesTransferred(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
                bytesTransferred: Int,
            ) = Unit

            override fun onTransferEnd(
                source: DataSource,
                dataSpec: DataSpec,
                isNetwork: Boolean,
            ) = Unit
        }

    /**
     * Once a film has shown a picture, wait out a server that restarts instead of failing. Before that,
     * Media3's own few retries report an unreachable server quickly.
     */
    private val patience =
        object : DefaultLoadErrorHandlingPolicy() {
            private fun serverAway(error: IOException) =
                everRendered && !live &&
                    when (error) {
                        is HttpDataSource.InvalidResponseCodeException -> error.responseCode in SERVER_AWAY
                        is HttpDataSource.HttpDataSourceException -> true
                        else -> false
                    }

            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val usual = super.getRetryDelayMsFor(loadErrorInfo)
                if (usual == C.TIME_UNSET) return usual
                if (serverAway(loadErrorInfo.exception)) {
                    away.value = true
                    return outageRetryMs(loadErrorInfo.errorCount) ?: C.TIME_UNSET
                }
                val limit = super.getMinimumLoadableRetryCount(loadErrorInfo.mediaLoadData.dataType)
                return if (loadErrorInfo.errorCount > limit) C.TIME_UNSET else usual
            }

            // The delay above decides when to give up, so the loader must not decide first.
            override fun getMinimumLoadableRetryCount(dataType: Int) = Int.MAX_VALUE

            // There is one server. Dropping a playlist because it restarted leaves nothing to play.
            override fun getFallbackSelectionFor(
                fallbackOptions: LoadErrorHandlingPolicy.FallbackOptions,
                loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo,
            ) = if (serverAway(loadErrorInfo.exception)) {
                null
            } else {
                super.getFallbackSelectionFor(fallbackOptions, loadErrorInfo)
            }
        }

    private val encodedAudio = MutableStateFlow(false)
    val passthrough = encodedAudio.asStateFlow()
    var subtitleStyle by mutableStateOf(output.subtitles)
    private var requestedSpeed = output.speed
    val speed get() = if (encodedAudio.value) PlaybackSpeed.Normal else requestedSpeed

    fun changeSpeed(speed: PlaybackSpeed) {
        if (encodedAudio.value) return
        requestedSpeed = speed
        player.setPlaybackSpeed(speed.rate)
    }

    var audioDelayMs: Long
        get() = if (encodedAudio.value) 0 else renderers.audioDelayMs
        set(value) {
            if (!encodedAudio.value) renderers.audioDelayMs = value.coerceIn(-1000L, 1000L)
        }

    /** Encoded sound leaves the device untouched, so nothing here can raise it. */
    var dialogue: DialogueBoost
        get() = if (encodedAudio.value) DialogueBoost.Off else renderers.dialogue.boost
        set(value) {
            if (!encodedAudio.value) renderers.dialogue.boost = value
        }

    var pictureFit by mutableStateOf(output.pictureFit)

    var subtitleDelayMs: Long
        get() = player.subtitleDelayMilliseconds
        set(value) {
            player.subtitleDelayMilliseconds = value.coerceIn(-30000L, 30000L)
        }

    private var switching: CompletableDeferred<Boolean>? = null
    private var switchPosition = 0L
    private var rendered = false
    private var transfer: StreamThroughput? = null
    private var focus: PlaybackFocus? = null
    private var resumeAfterFailure = false
    private var stoppedPosition: Long? = null
    private val resume = ResumePoint(startMs)

    /** How far [play] goes back after a pause. A room or a live channel leaves it at 0. */
    var rewindMs = 0L

    /** A TV is changing its refresh rate. The film starts once it has, if the viewer still wants it to. */
    private var holding = false
    private var wanted = false
    val playWhenReady get() = if (holding) wanted else player.playWhenReady

    private fun hold(on: Boolean) {
        // A room or a live channel keeps its own clock, so only the ordinary player waits.
        if (on == holding || (on && focus == null)) return
        if (on) wanted = player.playWhenReady
        holding = on
        setPlaying(wanted)
    }

    private fun setPlaying(playing: Boolean) {
        wanted = playing
        if (!playing) transfer?.stall = null
        player.playWhenReady = playing && !holding
        // The screen can change its rate just after the film fails. Leave the failure, and any offer to convert, up.
        val failed = current.value is PlaybackState.Failed || current.value == PlaybackState.CannotShowHdrCorrectly
        if (holding && !failed) current.value = now()
    }

    private fun now() =
        when (player.playbackState) {
            Player.STATE_ENDED -> {
                PlaybackState.Ended
            }

            Player.STATE_READY -> {
                when {
                    player.isPlaying -> PlaybackState.Playing
                    holding && wanted -> PlaybackState.Loading
                    else -> PlaybackState.Paused
                }
            }

            else -> {
                PlaybackState.Loading
            }
        }

    val positionMs get() = if (switching != null) switchPosition else stoppedPosition ?: player.currentPosition
    val durationMs get() = player.duration.takeIf { it > 0 }
    private var liveBaseMs = 0L
    val livePositionMs get() = liveBaseMs + player.currentPosition
    val liveStartMs get() = liveBuffer?.firstMs ?: 0L
    val liveEdgeMs get() = liveBuffer?.edgeMs ?: durationMs?.takeIf { player.isCurrentMediaItemSeekable }

    fun seekLive(atMs: Long?) {
        if (liveBuffer != null) {
            liveBaseMs = (atMs ?: liveBuffer.edgeMs).coerceIn(liveBuffer.firstMs, liveBuffer.edgeMs)
            prepare(selector.original, 0)
        } else if (atMs == null && !player.isCurrentMediaItemSeekable) {
            // Without a rewind file a fresh reader is the only way back to the live transport stream.
            prepare(selector.original, C.TIME_UNSET)
        } else if (atMs == null) {
            player.seekToDefaultPosition()
        } else {
            seekTo(atMs)
        }
        if (atMs == null) player.play()
    }

    val audioSessionId get() = player.audioSessionId
    val audioChannels get() = player.audioFormat?.channelCount ?: 0
    private var picture: FitPicture? = null

    fun sampleLight(receive: (Int, Int) -> Unit) {
        picture?.sampleLight(receive)
    }

    private var fileVideo = original.video
    private var savedStereo = (original as? Original.Download)?.stereoHint
    var pictureSize by mutableStateOf(Size(0, 0))
        private set
    var stereoLayout by mutableStateOf<StereoLayout?>(null)
        private set

    private fun detectedLayout(): StereoLayout? {
        val hint = fileVideo?.stereo ?: savedStereo
        val format = player.videoFormat ?: return hint
        val horizontal =
            when (format.stereoMode) {
                C.STEREO_MODE_LEFT_RIGHT -> true
                C.STEREO_MODE_TOP_BOTTOM -> false
                C.STEREO_MODE_MONO -> return null
                else -> return hint
            }
        return hint?.takeIf { it.sideBySide == horizontal }
            ?: StereoLayout.packed(horizontal, format.width, format.height)
    }

    private var videoRetry = false
    private var decoderName: String? = null
    private var startNoted = false
    private val fromDownload = original is Original.Download

    /** Formats, decoder and error names only: nothing that names the title, its file or the server. */
    private fun note(
        name: String,
        error: PlaybackException? = null,
        status: Int? = null,
        recovery: Recovery? = null,
    ) {
        val failed = (error as? ExoPlaybackException)?.rendererFormat
        val video = player.videoFormat ?: failed?.takeIf { MimeTypes.isVideo(it.sampleMimeType) }
        val audio = player.audioFormat ?: failed?.takeIf { MimeTypes.isAudio(it.sampleMimeType) }
        val decoder = decoderName
        Diagnostics.record(Area.Playback, name) {
            name(Field.Source, if (fromDownload) PlaybackSource.Download else PlaybackSource.Stream)
            word(Field.Error, error?.errorCodeName)
            number(Field.HttpStatus, status)
            name(Field.Recovery, recovery)
            word(Field.Container, video?.containerMimeType)
            word(Field.Video, video?.sampleMimeType)
            number(Field.Width, video?.width?.takeIf { it > 0 })
            number(Field.Height, video?.height?.takeIf { it > 0 })
            number(Field.FrameRate, video?.frameRate?.takeIf { it > 0 })
            name(Field.Range, video?.sourceRange()?.let(RangeName::of))
            word(Field.Audio, audio?.sampleMimeType)
            number(Field.Channels, audio?.channelCount?.takeIf { it > 0 })
            word(Field.Decoder, decoder)
            flag(Field.Passthrough, output.audioPassthrough)
            error?.let(::thrown)
        }
    }

    val stats =
        player.playbackStats(
            appContext,
            display = { picture?.display },
            file = { fileVideo },
            decoder = { renderers.videoDecoder ?: decoderName?.let { VideoDecoder(it, null) } },
            videoRetry = { videoRetry },
        )
    val droppedFrames get() =
        player.videoDecoderCounters?.run {
            ensureUpdated()
            droppedBufferCount
        }

    // Media3 can clear the groups on a fatal error. Keep the viewer's choices for the fallback.
    private var lastSelection = emptyList<PlaybackTrack>()
    val tracks: List<PlaybackTrack>
        get() {
            if (stoppedPosition == null &&
                (player.playerError == null || player.currentTracks.groups.isNotEmpty())
            ) {
                return liveTracks
            }
            val text = online?.first ?: return lastSelection
            if (!text.selected) return lastSelection + text
            return lastSelection.filter { it.audio } + text
        }

    private val liveTracks get() =
        player.currentTracks.groups.flatMapIndexed { groupIndex, group ->
            (0 until group.length)
                .filter {
                    group.isTrackSupported(it) &&
                        group.type in setOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT)
                }.map {
                    val format = group.getTrackFormat(it)
                    // Subtitles parsed during extraction carry their original format in codecs.
                    val mime =
                        if (format.sampleMimeType ==
                            MimeTypes.APPLICATION_MEDIA3_CUES
                        ) {
                            format.codecs
                        } else {
                            format.sampleMimeType
                        }
                    val text = group.type == C.TRACK_TYPE_TEXT
                    val channels = format.channelCount.takeIf { count -> !text && count > 0 }
                    val flags = selector.original.rolesFor(format, text)
                    PlaybackTrack(
                        groupIndex,
                        it,
                        mime,
                        format.language,
                        format.label,
                        group.isTrackSelected(it) && (!text || online?.first?.selected != true),
                        channels = channels,
                        commentary = flags?.commentary == true || format.roleFlags and C.ROLE_FLAG_COMMENTARY != 0,
                        forced = text && format.selectionFlags and C.SELECTION_FLAG_FORCED != 0,
                        sidecarId = format.id?.substringAfter(SIDECAR_PREFIX, "")?.toLongOrNull(),
                        sdh =
                            flags?.sdh == true ||
                                (text && format.roleFlags and C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND != 0),
                    )
                }
        } + listOfNotNull(online?.first)

    init {
        require(startMs >= 0)
        if (preferences != LanguageDefaults()) {
            player.trackSelectionParameters =
                player.trackSelectionParameters
                    .buildUpon()
                    .apply {
                        preferences.audio?.let(::setPreferredAudioLanguage)
                        when (preferences.mode) {
                            SubtitleMode.Automatic -> {
                                preferences.subtitles?.let(::setPreferredTextLanguage)
                            }

                            SubtitleMode.Off -> {
                                setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            }

                            SubtitleMode.Foreign, SubtitleMode.Always -> {
                                setPreferredTextLanguage(preferences.textLanguage)
                            }
                        }
                    }.build()
        }
        decoders.attach(player)
        // A compressed source may still decode to PCM. Only the output track tells us.
        player.addAnalyticsListener(
            object : AnalyticsListener {
                override fun onLoadCompleted(
                    eventTime: AnalyticsListener.EventTime,
                    loadEventInfo: LoadEventInfo,
                    mediaLoadData: MediaLoadData,
                ) {
                    if (player.isPlaying && speed == PlaybackSpeed.Normal &&
                        mediaLoadData.dataType == C.DATA_TYPE_MEDIA && mediaLoadData.trackType != C.TRACK_TYPE_TEXT
                    ) {
                        transfer?.completedSegment(loadEventInfo.bytesLoaded, loadEventInfo.loadDurationMs)
                    }
                }

                override fun onVideoDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    this@OriginalPlayback.decoderName = decoderName
                }

                override fun onVideoDecoderReleased(
                    eventTime: AnalyticsListener.EventTime,
                    decoderName: String,
                ) {
                    this@OriginalPlayback.decoderName = null
                }

                override fun onAudioTrackInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    audioTrackConfig: AudioSink.AudioTrackConfig,
                ) {
                    encodedAudio.value = !Util.isEncodingLinearPcm(audioTrackConfig.encoding)
                    if (player.playbackParameters.speed != speed.rate) player.setPlaybackSpeed(speed.rate)
                }
            },
        )
        player.addListener(
            object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    rendered = true
                    everRendered = true
                    sessionRestarting = false
                    Log.d("PlayerPerf", "video-frame")
                    if (!startNoted) note("started")
                    startNoted = true
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (stoppedPosition != null) return
                    transfer?.stall = null
                    transfer?.windows?.clear()
                    switching?.let {
                        it.complete(false)
                        return
                    }
                    val status =
                        generateSequence<Throwable>(error) { it.cause }
                            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                            .firstOrNull()
                            ?.responseCode
                    val recover = onMissing.takeUnless { (selector.original as? Original.Stream)?.converted == true }
                    if (recover != null && (status == 404 || status == 410 || status == 416)) {
                        note("original-missing", error, status)
                        onMissing = null
                        current.value = PlaybackState.Loading
                        recover()
                        return
                    }
                    val restart = onSessionLost
                    if (restart != null && everRendered && !sessionRestarting && status != null &&
                        (selector.original as? Original.Stream)?.converted == true && status !in KEEPS_SESSION
                    ) {
                        note("session-lost", error, status)
                        sessionRestarting = true
                        away.value = true
                        current.value = PlaybackState.Loading
                        restart()
                        return
                    }
                    val format = (error as? ExoPlaybackException)?.rendererFormat
                    val mime = format?.sampleMimeType
                    val first = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                    val last = PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                    if (status == null && error.errorCode in first..last) {
                        when {
                            !triedSoftware &&
                                MimeTypes.isVideo(
                                    mime,
                                ) && decoders.activeVideoMode != DecoderMode.FFMPEG -> {
                                note("software-video-decoder", error)
                                videoRetry = true
                                decoders.selectVideoDecoder(DecoderMode.FFMPEG)
                            }

                            !triedSoftware &&
                                MimeTypes.isAudio(
                                    mime,
                                ) && decoders.activeAudioMode != DecoderMode.FFMPEG -> {
                                note("software-audio-decoder", error)
                                decoders.selectAudioDecoder(DecoderMode.FFMPEG)
                            }

                            else -> {
                                val range = format?.sourceRange()
                                val hdr = range.isHdr() && context.cannotOutput(range)
                                note(if (hdr) "hdr-unsupported" else "failed", error, status, Recovery.ChooseVersion)
                                pauseForFailure()
                                current.value =
                                    if (hdr) {
                                        PlaybackState.CannotShowHdrCorrectly
                                    } else {
                                        val problem =
                                            when {
                                                MimeTypes.isVideo(mime) -> Incompatibility.Video
                                                MimeTypes.isAudio(mime) -> Incompatibility.Audio
                                                mime == null -> Incompatibility.Decoder
                                                else -> null
                                            }
                                        PlaybackState.Failed(error.errorCodeName, Recovery.ChooseVersion, problem)
                                    }
                                return
                            }
                        }
                        triedSoftware = true
                        player.prepare()
                    } else {
                        val interrupted =
                            original is Original.Stream &&
                                (
                                    error.errorCode in
                                        setOf(
                                            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                                            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                                        ) || status in SERVER_AWAY
                                )
                        val recovery = if (interrupted) Recovery.RetryOriginal else Recovery.None
                        note("failed", error, status, recovery)
                        val problem =
                            Incompatibility.Container.takeIf {
                                status == null &&
                                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                            }
                        pauseForFailure()
                        current.value = PlaybackState.Failed(error.errorCodeName, recovery, problem)
                    }
                }

                override fun onEvents(
                    player: Player,
                    events: Player.Events,
                ) {
                    if (player.playerError != null || stoppedPosition != null) return
                    if (player.playbackState == Player.STATE_IDLE) away.value = false
                    if (events.contains(Player.EVENT_TRACKS_CHANGED) && player.currentTracks.groups.isNotEmpty()) {
                        lastSelection = tracks.filter { it.selected && it.onlineId == null }
                    }
                    if (events.containsAny(
                            Player.EVENT_VIDEO_SIZE_CHANGED,
                            Player.EVENT_TRACKS_CHANGED,
                            Player.EVENT_RENDERED_FIRST_FRAME,
                        )
                    ) {
                        val size = player.videoSize
                        pictureSize = Size(size.width, size.height)
                        stereoLayout = detectedLayout()
                    }
                    val videos = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                    if (videos.isNotEmpty() &&
                        videos.all { group ->
                            (0 until group.length).all { i ->
                                val range = group.getTrackFormat(i).sourceRange()
                                range.isHdr() && (!group.isTrackSupported(i, true) || context.cannotOutput(range))
                            }
                        }
                    ) {
                        switching?.let {
                            it.complete(false)
                            return
                        }
                        if (current.value != PlaybackState.CannotShowHdrCorrectly) {
                            note("hdr-unsupported")
                            pauseForFailure()
                        }
                        current.value = PlaybackState.CannotShowHdrCorrectly
                        return
                    }
                    // A live channel has no conversion to offer, so keep whatever part of it plays.
                    val skipped = if (live) null else skipped()
                    if (skipped != null) {
                        switching?.let {
                            it.complete(false)
                            return
                        }
                        if (current.value.incompatibleOriginal == null) {
                            note("failed", recovery = Recovery.ChooseVersion)
                            pauseForFailure()
                            val code = PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                            val reason = PlaybackException.getErrorCodeName(code)
                            current.value = PlaybackState.Failed(reason, Recovery.ChooseVersion, skipped)
                        }
                        return
                    }
                    switching?.let { pending ->
                        when (player.playbackState) {
                            Player.STATE_IDLE, Player.STATE_BUFFERING -> {
                                Unit
                            }

                            Player.STATE_ENDED -> {
                                pending.complete(false)
                            }

                            Player.STATE_READY -> {
                                if (rendered) {
                                    pending.complete(
                                        player.isCurrentMediaItemSeekable && !player.isCurrentMediaItemLive,
                                    )
                                }
                            }
                        }
                        return
                    }
                    if (!player.isPlaying || events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
                        speed != PlaybackSpeed.Normal
                    ) {
                        transfer?.segments?.clear()
                    }
                    if (!player.playWhenReady || events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
                        requestedSpeed != PlaybackSpeed.Normal
                    ) {
                        transfer?.windows?.clear()
                        transfer?.stall = null
                    } else if (player.playbackState != Player.STATE_BUFFERING) {
                        transfer?.stall = null
                    } else if (current.value == PlaybackState.Playing) {
                        transfer?.beginStall()
                    }
                    if (player.playbackState == Player.STATE_ENDED && focus != null) pause()
                    current.value = now()
                }
            },
        )
        prepare(original, if (live) C.TIME_UNSET else startMs)
        if (autoplay) player.play()
    }

    val stall get() = transfer?.stall

    fun canReturnToOriginal(kbps: Int) =
        player.isPlaying && speed == PlaybackSpeed.Normal && transfer?.fitsOriginal(kbps) == true

    suspend fun measureRebuffer(): Rebuffer.Measurement? {
        val active = stall ?: return null
        repeat(2) {
            delay(2000)
            if (active !== stall || !player.playWhenReady) return null
            transfer?.sample(active)?.let { return it }
        }
        return null
    }

    /** Keep the previous stream and overrides alive until the new file has rendered at the same time. */
    suspend fun switchStream(
        stream: Original.Stream,
        audio: PlaybackTrack?,
    ): Boolean {
        val previous = selector.original as Original.Stream
        val parameters = player.trackSelectionParameters
        val selected = tracks.filter { it.selected && it.onlineId == null }
        val subtitle = selected.singleOrNull { !it.audio }
        val converted = stream.converted
        val previousState = current.value
        switchPosition = positionMs
        stoppedPosition = null
        current.value = PlaybackState.Loading
        var accepted = false
        try {
            val pending = CompletableDeferred<Boolean>()
            switching = pending
            rendered = false
            selector.original = stream
            fileVideo = stream.video
            player.trackSelectionParameters =
                parameters
                    .buildUpon()
                    .clearOverrides()
                    .setTrackTypeDisabled(
                        C.TRACK_TYPE_TEXT,
                        previousState.hidesText(subtitle, C.TRACK_TYPE_TEXT in parameters.disabledTrackTypes),
                    ).build()
            prepare(stream, switchPosition)
            if (withTimeoutOrNull(if (converted) 50000L else 20000L) { pending.await() } != true) return false
            val matches =
                replacementTracks(switchPosition, player.currentPosition, converted, audio, subtitle, liveTracks)
                    ?: return false
            val selection = player.trackSelectionParameters.buildUpon()
            for (match in matches) {
                val group = player.currentTracks.groups[match.group]
                selector.picked(group, match.index)
                selection.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, match.index))
            }
            player.trackSelectionParameters = selection.build()
            if (resumeAfterFailure) play()
            accepted = true
            return true
        } finally {
            if (!accepted) {
                selector.original = previous
                fileVideo = previous.video
                player.trackSelectionParameters = parameters
                if (previousState.incompatibleOriginal != null) {
                    // Re-preparing a known failure would restart the decoder ladder.
                    stoppedPosition = switchPosition
                    lastSelection = selected
                    player.stop()
                    current.value = previousState
                } else {
                    prepare(previous, switchPosition)
                }
            }
            switching = null
            if (accepted && player.playbackState == Player.STATE_READY) {
                current.value = if (player.isPlaying) PlaybackState.Playing else PlaybackState.Paused
            }
        }
    }

    fun reopen(
        stream: Original.Stream,
        position: Long,
    ) {
        selector.original = stream
        online = null
        fileVideo = stream.video
        savedStereo = null
        videoRetry = false
        startNoted = false
        player.trackSelectionParameters =
            player.trackSelectionParameters
                .buildUpon()
                .clearOverrides()
                .build()
        prepare(stream, position)
    }

    fun unavailable() {
        pause()
        current.value = PlaybackState.Failed("Original unavailable", Recovery.MissingOriginal)
    }

    private fun prepare(
        original: Original,
        startMs: Long,
    ) {
        transfer = (original as? Original.Stream)?.let { StreamThroughput(appContext, it) }
        lastSelection = emptyList()
        val rest = (original as? Original.Stream)?.rest.orEmpty()
        val source =
            if (original is Original.Stream && rest.isNotEmpty()) {
                val whole = ConcatenatingMediaSource2.Builder()
                for (file in listOf(original) + rest) whole.add(source(file), file.durationMs)
                whole.build()
            } else {
                source(original)
            }
        player.setMediaSource(source, startMs)
        player.prepare()
    }

    private fun source(original: Original): MediaSource {
        val (uri, video) =
            when (original) {
                is Original.Stream -> {
                    val http = OkHttpDataSource.Factory(original.calls).setTransferListener(transfer)
                    Uri.parse(original.url.toString()) to
                        DataSource.Factory { http.createDataSource().apply { addTransferListener(answered) } }
                }

                is Original.Download -> {
                    Uri.fromFile(original.file) to FileDataSource.Factory()
                }
            }
        val base = liveBaseMs
        val sources =
            if (liveBuffer != null) {
                DataSource.Factory { LiveSource(liveBuffer, base) }
            } else {
                video.withSidecars(original.subtitles)
            }
        val item =
            MediaItem
                .Builder()
                .setUri(uri)
                .setSubtitleConfigurations(original.subtitles.map { it.track.configuration() })
                .build()
        return DefaultMediaSourceFactory(sources, OriginalExtractors())
            .setLoadErrorHandlingPolicy(patience)
            .withFfmpegSubtitles(sources)
            .createMediaSource(item)
    }

    private fun loadControl(): LoadControl {
        val defaults = DefaultLoadControl.Builder()
        // A live channel has nothing further ahead to read.
        if (live || liveBuffer != null) return defaults.build()
        return defaults
            .setBufferDurationsMs(
                BUFFER_AHEAD_MS,
                BUFFER_AHEAD_MS,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            ).setTargetBufferBytes(BufferSize.of(output.buffer).bytes)
            .build()
    }

    /** A new conversion couldn't be opened either. Retry asks again. */
    fun lost() {
        away.value = false
        pauseForFailure()
        current.value = PlaybackState.Failed("Connection lost", Recovery.RetryOriginal)
    }

    /** Parse before swapping cues. The original, its clock and its selected streams keep running. */
    suspend fun applySubtitle(source: SubtitleSource) {
        val track = source.track
        val srt = track.format == Sidecar.Format.Srt
        val parsed =
            withContext(Dispatchers.Default) {
                val data = requireNotNull(source.read())
                val parser = if (srt) SubripParser() else WebvttParser()
                parser.parseToLegacySubtitle(data, 0, data.size).also { require(it.eventTimeCount > 0) }
            }
        online = PlaybackTrack(
            -1,
            0,
            if (srt) MimeTypes.APPLICATION_SUBRIP else MimeTypes.TEXT_VTT,
            track.language,
            track.label,
            true,
            forced = track.forced,
            sdh = track.sdh,
            onlineId = track.id,
        ) to parsed
    }

    val seriesName get() = showTracks?.seriesName
    var seriesAudioOffer by mutableStateOf<SeriesAudio.Language?>(null)
        private set

    fun answerSeriesAudio(wholeSeries: Boolean) {
        val choice = seriesAudioOffer ?: return
        if (wholeSeries) showTracks?.setSeriesAudio(choice)
        seriesAudioOffer = null
    }

    fun select(track: PlaybackTrack) {
        val available = liveTracks
        if (stoppedPosition != null || track !in available) return
        if (track.onlineId != null) {
            online = online?.let { track.copy(selected = true) to it.second }
            return
        }
        val group = player.currentTracks.groups[track.group]
        if (group.type == C.TRACK_TYPE_TEXT) hideOnlineSubtitle()
        selector.picked(group, track.index)
        player.trackSelectionParameters =
            player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(group.type, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, track.index))
                .build()
        showTracks?.rememberLanguage(group.type, group.getTrackFormat(track.index))
        if (group.type == C.TRACK_TYPE_AUDIO && showTracks != null) {
            val previous = available.firstOrNull { it.selected && it.audio }
            seriesAudioOffer = showTracks.takeSeriesAudioOffer(track, previous?.language)
        }
    }

    private fun hideOnlineSubtitle() {
        online = online?.let { it.first.copy(selected = false) to it.second }
    }

    fun subtitlesOff() {
        hideOnlineSubtitle()
        player.trackSelectionParameters =
            player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
        showTracks?.rememberSubtitlesOff()
    }

    /** A paused seek can land one millisecond short. The receiver already played the last frame. */
    fun finishOnReceiver(durationMs: Long) {
        stoppedPosition = durationMs
        player.stop()
        current.value = PlaybackState.Ended
    }

    fun seekTo(positionMs: Long) {
        transfer?.stall = null
        transfer?.windows?.clear()
        transfer?.segments?.clear()
        if (switching != null) switchPosition = positionMs.coerceAtLeast(0)
        resume.chose(positionMs)
        player.seekTo(positionMs.coerceAtLeast(0))
    }

    /** Re-prepare the failed source in place: Media3 retains its position and track overrides. */
    fun retryOriginal() {
        if ((current.value as? PlaybackState.Failed)?.recovery != Recovery.RetryOriginal) return
        current.value = PlaybackState.Loading
        sessionRestarting = false
        player.prepare()
        if (resumeAfterFailure) play()
    }

    /** Only the local Android player owns focus. A room or Quest remote has its own playback clock. */
    fun startLocal(play: Boolean = true) {
        focus?.let {
            it.active = true
            return
        }
        player.setWakeMode(C.WAKE_MODE_LOCAL)
        focus = PlaybackFocus(appContext, ::setPlaying)
        if (!play) return
        when (current.value) {
            PlaybackState.Loading, PlaybackState.Playing, PlaybackState.Paused -> play()
            else -> Unit
        }
    }

    fun stopLocal() {
        focus?.active = false
        pause()
    }

    /** Keep the audio clock and the viewer's selections, without decoding video for a sleeping display. */
    fun audioOnly(enabled: Boolean) {
        player.trackSelectionParameters =
            player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, enabled)
                .build()
    }

    private fun pauseForFailure() {
        resumeAfterFailure = playWhenReady
        // Otherwise the end of a hold would start the failed film.
        wanted = false
        focus?.abandon()
        player.pause()
    }

    fun pause() {
        resumeAfterFailure = false
        focus?.abandon()
        transfer?.stall = null
        transfer?.windows?.clear()
        if (holding) setPlaying(false)
        player.pause()
    }

    fun play() {
        resumeAfterFailure = false
        if (current.value == PlaybackState.Paused && !player.playWhenReady) {
            resume.after(positionMs, rewindMs)?.let(::seekTo)
        }
        focus?.play() ?: player.play()
    }

    @Composable
    fun Video(
        modifier: Modifier = Modifier,
        onFrame: ((Rect) -> Unit)? = null,
        subtitleRight: Int = Int.MAX_VALUE,
        projection: Projection? = null,
    ) {
        val cues = rememberCuesState(player)
        val subtitle = online?.takeIf { it.first.selected }?.second

        fun currentCues() = subtitle?.getCues((positionMs - subtitleDelayMs) * 1000L)?.toList()
        var external by remember(subtitle) { mutableStateOf(currentCues()) }
        LaunchedEffect(subtitle) {
            if (subtitle != null) {
                while (true) {
                    external = currentCues()
                    delay(50)
                }
            }
        }
        key(player) {
            AndroidView(
                factory = {
                    val rate = if (output.matchFrameRate) FilmRate(it, ::hold) else null
                    FitPicture(it, player, rate, onFrame).also { view -> picture = view }
                },
                modifier = modifier.fillMaxSize(),
                onRelease = {
                    if (picture === it) picture = null
                    it.release()
                },
                update = {
                    it.projection = projection
                    it.fit = pictureFit
                    it.showSubtitles(subtitleStyle, external ?: cues.cues, subtitleRight)
                },
            )
        }
    }

    private fun skipped(): Incompatibility? {
        fun playable(type: Int) =
            player.currentTracks.groups.filter { it.type == type }.map { group ->
                (0 until group.length).any { group.isTrackSupported(it, true) }
            }
        return skippedTrack(
            playable(C.TRACK_TYPE_VIDEO),
            playable(C.TRACK_TYPE_AUDIO),
            pictured = fromDownload || fileVideo != null,
            audible = selector.original.hasAudio,
        )
    }

    override fun close() {
        focus?.abandon()
        decoders.detach()
        player.release()
    }
}
