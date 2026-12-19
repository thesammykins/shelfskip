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
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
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
import com.sammykins.player.model.audioLanguage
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

sealed interface Original {
    val roles: Map<TrackSignature, TrackRoles>
    val originalLanguage: String?
    val subtitles: List<SubtitleSource>
    val video: VideoFormat?

    class Stream(
        val url: HttpUrl,
        val calls: Call.Factory,
        override val roles: Map<TrackSignature, TrackRoles> = emptyMap(),
        override val subtitles: List<SubtitleSource> = emptyList(),
        override val video: VideoFormat? = null,
        override val originalLanguage: String? = null,
    ) : Original

    class Download(
        val file: File,
        override val roles: Map<TrackSignature, TrackRoles> = emptyMap(),
        override val subtitles: List<SubtitleSource> = emptyList(),
        override val video: VideoFormat? = null,
        val stereoHint: StereoLayout? = null,
        override val originalLanguage: String? = null,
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

sealed interface PlaybackState {
    data object Loading : PlaybackState

    data object Playing : PlaybackState

    data object Paused : PlaybackState

    data object Ended : PlaybackState

    data object CannotShowHdrCorrectly : PlaybackState

    data class Failed(
        val reason: String,
        val recovery: Recovery,
    ) : PlaybackState {
        enum class Recovery { None, RetryOriginal, ChooseVersion, MissingOriginal }
    }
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
)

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
    private var onMissing: (() -> Unit)? = null,
) : AutoCloseable {
    private val appContext = context.applicationContext
    private var online by mutableStateOf<Pair<PlaybackTrack, Subtitle>?>(null)
    private val preferences = showTracks?.applyTo(languages) ?: languages
    private val selector = LanguageSelector(context, preferences, original, showTracks)
    private val decoders = DecoderManager()
    private var triedSoftware = false
    private val renderers = OutputRenderers(context, output)
    private val player =
        ExoPlayer
            .Builder(context, renderers.setDecoderManager(decoders))
            .setTrackSelector(selector)
            .setVideoChangeFrameRateStrategy(
                if (output.matchFrameRate && android.os.Build.VERSION.SDK_INT < 31) {
                    C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
                } else {
                    C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
                },
            ).build()
    private val current = MutableStateFlow<PlaybackState>(PlaybackState.Loading)
    val state = current.asStateFlow()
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

    var subtitleDelayMs: Long
        get() = player.subtitleDelayMilliseconds
        set(value) {
            player.subtitleDelayMilliseconds = value.coerceIn(-30000L, 30000L)
        }

    private var switching: CompletableDeferred<Boolean>? = null
    private var switchPosition = 0L
    private var rendered = false
    val playWhenReady get() = player.playWhenReady
    val positionMs get() = if (switching != null) switchPosition else player.currentPosition
    val durationMs get() = player.duration.takeIf { it > 0 }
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
    val tracks get() =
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
                    Log.d("PlayerPerf", "video-frame")
                    if (!startNoted) note("started")
                    startNoted = true
                }

                override fun onPlayerError(error: PlaybackException) {
                    switching?.let {
                        it.complete(false)
                        return
                    }
                    val status =
                        generateSequence<Throwable>(error) { it.cause }
                            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                            .firstOrNull()
                            ?.responseCode
                    val recover = onMissing
                    if (recover != null && (status == 404 || status == 410 || status == 416)) {
                        note("original-missing", error, status)
                        onMissing = null
                        current.value = PlaybackState.Loading
                        recover()
                        return
                    }
                    val format = (error as? ExoPlaybackException)?.rendererFormat
                    val mime = format?.sampleMimeType
                    val first = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                    val last = PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                    if (error.errorCode in first..last) {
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
                                val hdr = format?.sourceRange().isHdr()
                                note(if (hdr) "hdr-unsupported" else "failed", error, status, Recovery.ChooseVersion)
                                current.value =
                                    if (hdr) {
                                        PlaybackState.CannotShowHdrCorrectly
                                    } else {
                                        PlaybackState.Failed(error.errorCodeName, Recovery.ChooseVersion)
                                    }
                                return
                            }
                        }
                        triedSoftware = true
                        player.prepare()
                    } else {
                        val interrupted =
                            original is Original.Stream && error.errorCode in
                                setOf(
                                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                                )
                        val recovery = if (interrupted) Recovery.RetryOriginal else Recovery.None
                        note("failed", error, status, recovery)
                        current.value = PlaybackState.Failed(error.errorCodeName, recovery)
                    }
                }

                override fun onEvents(
                    player: Player,
                    events: Player.Events,
                ) {
                    if (player.playerError != null) return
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
                        player.pause()
                        if (current.value != PlaybackState.CannotShowHdrCorrectly) note("hdr-unsupported")
                        current.value = PlaybackState.CannotShowHdrCorrectly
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
                    current.value =
                        when (player.playbackState) {
                            Player.STATE_ENDED -> PlaybackState.Ended
                            Player.STATE_READY -> if (player.isPlaying) PlaybackState.Playing else PlaybackState.Paused
                            else -> PlaybackState.Loading
                        }
                }
            },
        )
        prepare(original, startMs)
        if (autoplay) player.play()
    }

    /** Keep the previous stream and overrides alive until the new file has rendered at the same time. */
    suspend fun switchStream(
        stream: Original.Stream,
        audio: PlaybackTrack?,
    ): Boolean {
        val previous = selector.original as Original.Stream
        val parameters = player.trackSelectionParameters
        val subtitle = tracks.singleOrNull { it.selected && it.mime?.startsWith("audio/") != true }
        val converted = stream.url.encodedPath.endsWith(".m3u8")
        switchPosition = positionMs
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
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, subtitle == null || subtitle.onlineId != null)
                    .build()
            prepare(stream, switchPosition)
            if (withTimeoutOrNull(if (converted) 50000L else 20000L) { pending.await() } != true) return false
            if (kotlin.math.abs(player.currentPosition - switchPosition) > 2000L) return false
            val available = tracks
            val selection = player.trackSelectionParameters.buildUpon()
            for (wanted in listOfNotNull(audio, subtitle)) {
                if (wanted.onlineId != null) continue
                val sound = wanted == audio
                val candidates = available.filter { (it.mime?.startsWith("audio/") == true) == sound }
                val match = if (sound && converted) candidates.singleOrNull() else candidates.match(wanted)
                if (match == null) return false
                val group = player.currentTracks.groups[match.group]
                selection.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, match.index))
            }
            player.trackSelectionParameters = selection.build()
            accepted = true
            return true
        } finally {
            switching = null
            if (!accepted) {
                selector.original = previous
                fileVideo = previous.video
                player.trackSelectionParameters = parameters
                prepare(previous, switchPosition)
            } else if (player.playbackState == Player.STATE_READY) {
                current.value = if (player.isPlaying) PlaybackState.Playing else PlaybackState.Paused
            }
        }
    }

    private fun List<PlaybackTrack>.match(wanted: PlaybackTrack): PlaybackTrack? {
        if (wanted.sidecarId != null) singleOrNull { it.sidecarId == wanted.sidecarId }?.let { return it }
        val matches =
            filter {
                audioLanguage(it.language) == audioLanguage(wanted.language) && it.commentary == wanted.commentary &&
                    it.forced == wanted.forced && it.sdh == wanted.sdh
            }
        return matches.singleOrNull()
            ?: matches.singleOrNull { it.label == wanted.label && it.channels == wanted.channels }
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
        current.value = PlaybackState.Failed("Original unavailable", Recovery.MissingOriginal)
    }

    private fun prepare(
        original: Original,
        startMs: Long,
    ) {
        val (uri, video) =
            when (original) {
                is Original.Stream -> {
                    Uri.parse(original.url.toString()) to
                        OkHttpDataSource
                            .Factory(original.calls)
                            .setTransferListener(StreamThroughput(appContext, original))
                }

                is Original.Download -> {
                    Uri.fromFile(original.file) to FileDataSource.Factory()
                }
            }
        val sources = video.withSidecars(original.subtitles)
        val item =
            MediaItem
                .Builder()
                .setUri(uri)
                .setSubtitleConfigurations(original.subtitles.map { it.track.configuration() })
                .build()
        val source =
            DefaultMediaSourceFactory(sources, OriginalExtractors())
                .withFfmpegSubtitles(sources)
                .createMediaSource(item)
        player.setMediaSource(source, startMs)
        player.prepare()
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
        val available = tracks
        if (track !in available) return
        if (track.onlineId != null) {
            online = online?.let { track.copy(selected = true) to it.second }
            return
        }
        val group = player.currentTracks.groups[track.group]
        if (group.type == C.TRACK_TYPE_TEXT) hideOnlineSubtitle()
        player.trackSelectionParameters =
            player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(group.type, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, track.index))
                .build()
        showTracks?.rememberLanguage(group.type, group.getTrackFormat(track.index))
        if (group.type == C.TRACK_TYPE_AUDIO && showTracks != null) {
            val previous = available.firstOrNull { it.selected && it.mime?.startsWith("audio/") == true }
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

    fun seekTo(positionMs: Long) {
        if (switching != null) switchPosition = positionMs.coerceAtLeast(0)
        player.seekTo(positionMs.coerceAtLeast(0))
    }

    /** Re-prepare the failed source in place: Media3 retains its position and track overrides. */
    fun retryOriginal() {
        if ((current.value as? PlaybackState.Failed)?.recovery != Recovery.RetryOriginal) return
        current.value = PlaybackState.Loading
        player.prepare()
    }

    fun pause() = player.pause()

    fun play() = player.play()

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
                factory = { FitPicture(it, player, output.matchFrameRate, onFrame).also { view -> picture = view } },
                modifier = modifier.fillMaxSize(),
                onRelease = {
                    if (picture === it) picture = null
                    it.release()
                },
                onReset = null,
                update = {
                    it.projection = projection
                    it.showSubtitles(subtitleStyle, external ?: cues.cues, subtitleRight)
                },
            )
        }
    }

    override fun close() {
        decoders.detach()
        player.release()
    }
}
