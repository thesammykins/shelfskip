package com.sammykins.player.playback

import android.content.Context
import android.graphics.Rect
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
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
import androidx.media3.ui.compose.state.rememberCuesState
import com.sammykins.player.model.SubtitleSource
import com.sammykins.player.model.TrackRoles
import com.sammykins.player.model.TrackSignature
import com.sammykins.player.playback.PlaybackState.Failed.Recovery
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.DecoderManager
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.DecoderMode
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegSubtitleExtractorsFactory
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.withFfmpegSubtitles
import io.github.anilbeesetti.nextlib.media3ext.renderer.subtitleDelayMilliseconds
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Call
import okhttp3.HttpUrl
import java.io.File

sealed interface Original {
    val roles: Map<TrackSignature, TrackRoles>
    val subtitles: List<SubtitleSource>

    class Stream(
        val url: HttpUrl,
        val calls: Call.Factory,
        override val roles: Map<TrackSignature, TrackRoles> = emptyMap(),
        override val subtitles: List<SubtitleSource> = emptyList(),
    ) : Original

    class Download(
        val file: File,
        override val roles: Map<TrackSignature, TrackRoles> = emptyMap(),
        override val subtitles: List<SubtitleSource> = emptyList(),
    ) : Original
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
)

/** Owns one original for its lifetime. All commands run on the main thread. */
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
    private var roles = original.roles
    private val preferences = showTracks?.applyTo(languages) ?: languages
    private val decoders = DecoderManager()
    private var triedSoftware = false
    private val renderers = OutputRenderers(context, output)
    private val player =
        ExoPlayer
            .Builder(context, renderers.setDecoderManager(decoders))
            .apply {
                if (preferences.mode == SubtitleMode.Foreign || preferences.mode == SubtitleMode.Always) {
                    setTrackSelector(LanguageSelector(context, preferences))
                }
            }.setVideoChangeFrameRateStrategy(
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

    val positionMs get() = player.currentPosition
    val durationMs get() = player.duration.takeIf { it > 0 }
    val stats = player.playbackStats()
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
                    val flags =
                        if (roles.isEmpty() || (!text && channels == null) ||
                            format.id?.startsWith(SIDECAR_PREFIX) == true
                        ) {
                            null
                        } else {
                            format.language?.let { language ->
                                roles[
                                    TrackSignature(
                                        language.substringBefore('-'),
                                        format.label?.takeIf(String::isNotBlank),
                                        channels,
                                    ),
                                ]
                            }
                        }
                    PlaybackTrack(
                        groupIndex,
                        it,
                        mime,
                        format.language,
                        format.label,
                        group.isTrackSelected(it),
                        channels = channels,
                        commentary = flags?.commentary == true || format.roleFlags and C.ROLE_FLAG_COMMENTARY != 0,
                        forced = text && format.selectionFlags and C.SELECTION_FLAG_FORCED != 0,
                        sdh =
                            flags?.sdh == true ||
                                (text && format.roleFlags and C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND != 0),
                    )
                }
        }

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
                    Log.d("PlayerPerf", "video-frame")
                }

                override fun onPlayerError(error: PlaybackException) {
                    val status =
                        generateSequence<Throwable>(error) { it.cause }
                            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                            .firstOrNull()
                            ?.responseCode
                    val recover = onMissing
                    if (recover != null && (status == 404 || status == 410 || status == 416)) {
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
                                decoders.selectVideoDecoder(DecoderMode.FFMPEG)
                            }

                            !triedSoftware &&
                                MimeTypes.isAudio(
                                    mime,
                                ) && decoders.activeAudioMode != DecoderMode.FFMPEG -> {
                                decoders.selectAudioDecoder(DecoderMode.FFMPEG)
                            }

                            else -> {
                                current.value =
                                    if (format?.hdrTypes()?.isNotEmpty() == true) {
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
                        current.value =
                            PlaybackState.Failed(
                                error.errorCodeName,
                                if (interrupted) Recovery.RetryOriginal else Recovery.None,
                            )
                    }
                }

                override fun onEvents(
                    player: Player,
                    events: Player.Events,
                ) {
                    if (player.playerError != null) return
                    val videos = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
                    if (videos.isNotEmpty() &&
                        videos.all { group ->
                            (0 until group.length).all { i ->
                                val types = group.getTrackFormat(i).hdrTypes()
                                types.isNotEmpty() && (!group.isTrackSupported(i, true) || context.cannotOutput(types))
                            }
                        }
                    ) {
                        player.pause()
                        current.value = PlaybackState.CannotShowHdrCorrectly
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

    fun reopen(
        stream: Original.Stream,
        position: Long,
    ) {
        roles = stream.roles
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
            DefaultMediaSourceFactory(sources, FfmpegSubtitleExtractorsFactory())
                .withFfmpegSubtitles(sources)
                .createMediaSource(item)
        player.setMediaSource(source, startMs)
        player.prepare()
    }

    fun select(track: PlaybackTrack) {
        require(track in tracks)
        val group = player.currentTracks.groups[track.group]
        player.trackSelectionParameters =
            player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(group.type, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, track.index))
                .build()
        showTracks?.rememberLanguage(group.type, track.language)
    }

    fun subtitlesOff() {
        player.trackSelectionParameters =
            player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
        showTracks?.rememberSubtitlesOff()
    }

    fun seekTo(positionMs: Long) = player.seekTo(positionMs.coerceAtLeast(0))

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
    ) {
        val cues = rememberCuesState(player)
        key(player) {
            AndroidView(
                factory = { FitPicture(it, player, output.matchFrameRate, onFrame) },
                modifier = modifier.fillMaxSize(),
                onRelease = { it.release() },
                onReset = null,
                update = { it.showSubtitles(subtitleStyle, cues.cues, subtitleRight) },
            )
        }
    }

    override fun close() {
        decoders.detach()
        player.release()
    }
}
