package com.sammykins.player.playback

import android.content.Context
import android.media.MediaFormat
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.ForwardingMediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import com.sammykins.player.model.SubtitleProvider
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory

/** Applied when an original opens. Passthrough always requires support from the current route. */
data class PlaybackOutput(
    val matchFrameRate: Boolean = true,
    val audioPassthrough: Boolean = true,
    val speed: PlaybackSpeed = PlaybackSpeed.Normal,
    val subtitles: SubtitleStyle = SubtitleStyle(),
    val subtitleProvider: SubtitleProvider = SubtitleProvider.Plex,
    val dialogue: DialogueBoost = DialogueBoost.Off,
    val pictureFit: PictureFit = PictureFit.Fit,
    /** Null until the viewer chooses: the largest this device can hold. */
    val buffer: BufferSize? = null,
)

/** How a picture of another shape uses the screen. */
enum class PictureFit {
    /** All of it, with bars. */
    Fit,

    /** The whole screen, losing the edges. */
    Fill,

    /** The whole screen, changing its shape. Corrects a file that carries the wrong one. */
    Stretch,
}

enum class PlaybackSpeed(
    val rate: Float,
) {
    Half(0.5f),
    ThreeQuarter(0.75f),
    Normal(1f),
    SlightlyFaster(1.1f),
    QuarterFaster(1.25f),
    HalfFaster(1.5f),
    Double(2f),
}

@OptIn(UnstableApi::class)
internal class OutputRenderers(
    context: Context,
    private val output: PlaybackOutput,
) : NextRenderersFactory(context) {
    val dialogue = DialogueProcessor().also { it.boost = output.dialogue }

    @Volatile
    var audioDelayMs = 0L

    @Volatile
    var videoDecoder: VideoDecoder? = null
        private set

    // Media3 can configure HEVC even when videoFormat still says Dolby Vision.
    override fun getCodecAdapterFactory(): MediaCodecAdapter.Factory {
        val factory = super.getCodecAdapterFactory()
        return MediaCodecAdapter.Factory { config ->
            val adapter = factory.createAdapter(config)
            if (!MimeTypes.isVideo(config.format.sampleMimeType)) return@Factory adapter
            val decoder = VideoDecoder(config.codecInfo.name, config.mediaFormat.getString(MediaFormat.KEY_MIME))
            videoDecoder = decoder
            object : ForwardingMediaCodecAdapter(adapter) {
                override fun getOutputFormat(): MediaFormat =
                    super.getOutputFormat().also { format ->
                        val transfer = format.getInteger(MediaFormat.KEY_COLOR_TRANSFER, -1)
                        videoDecoder = decoder.copy(outputTransfer = transfer.transferName())
                    }

                override fun release() {
                    videoDecoder = null
                    super.release()
                }
            }
        }
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParameters: Boolean,
    ): AudioSink {
        // The sink the parent builds, with the dialogue boost before Media3's own speed control.
        val sink =
            DefaultAudioSink
                .Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParameters)
                .setAudioProcessors(arrayOf(dialogue))
                .build()
        return object : ForwardingAudioSink(sink) {
            private var pcm = false

            override fun configure(config: AudioSink.AudioSinkConfig) {
                super.configure(config)
                pcm = config.format.sampleMimeType == MimeTypes.AUDIO_RAW
            }

            // Audio drives the media clock. Advancing the picture and captions together
            // makes sound later without editing buffers or moving the source position.
            override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
                val position = super.getCurrentPositionUs(sourceEnded)
                if (!pcm || position == AudioSink.CURRENT_POSITION_NOT_SET) return position
                return position + audioDelayMs * 1000
            }

            override fun supportsFormat(format: Format) =
                (output.audioPassthrough || format.sampleMimeType == MimeTypes.AUDIO_RAW) && sink.supportsFormat(format)

            override fun getFormatSupport(format: Format) =
                if (output.audioPassthrough || format.sampleMimeType == MimeTypes.AUDIO_RAW) {
                    sink.getFormatSupport(format)
                } else {
                    AudioSink.SINK_FORMAT_UNSUPPORTED
                }

            override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
                if (output.audioPassthrough) {
                    sink.getFormatOffloadSupport(
                        format,
                    )
                } else {
                    AudioOffloadSupport.DEFAULT_UNSUPPORTED
                }
        }
    }
}
