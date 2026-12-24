package com.sammykins.player.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/** Raises quiet sound by up to [gain] and speech by [voice] over the rest. Loud scenes keep their level. */
enum class DialogueBoost(
    internal val gain: Float,
    internal val voice: Float,
) {
    Off(1f, 1f),
    Low(2f, 1.25f),
    High(4f, 1.6f),
}

/** Works on decoded sound only. Encoded sound passes to the receiver without reaching it. */
@OptIn(UnstableApi::class)
internal class DialogueProcessor : BaseAudioProcessor() {
    @Volatile
    var boost = DialogueBoost.Off
    private var peak = 0f
    private var gain = 1f
    private var frame = FloatArray(0)
    private var attack = 0f
    private var release = 0f

    override fun onConfigure(format: AudioFormat) =
        if (format.encoding == C.ENCODING_PCM_16BIT) format else AudioFormat.NOT_SET

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        peak = 0f
        gain = 1f
        frame = FloatArray(inputAudioFormat.channelCount.coerceAtLeast(0))
        attack = 1 - exp(-1 / (0.001f * inputAudioFormat.sampleRate))
        release = exp(-1 / (0.4f * inputAudioFormat.sampleRate))
    }

    override fun queueInput(input: ByteBuffer) {
        // Media3 drains a processor with the shared empty buffer, which can't be copied into itself.
        if (!input.hasRemaining()) return
        val output = replaceOutputBuffer(input.remaining())
        val boost = boost
        if (boost == DialogueBoost.Off) {
            output.put(input).flip()
            return
        }
        while (input.hasRemaining()) {
            for (i in frame.indices) frame[i] = input.getShort() / FULL_SCALE
            raiseVoice(boost.voice)
            val loudest = frame.maxOf(::abs)
            peak = maxOf(loudest, peak * release)
            val wanted = minOf(boost.gain, CEILING / peak.coerceAtLeast(CEILING / boost.gain))
            // Follow a sudden bang within a millisecond instead of stepping, but never let it clip.
            gain = minOf(gain + (wanted - gain) * attack, 1 / loudest.coerceAtLeast(1 / FULL_SCALE))
            for (sample in frame) {
                output.putShort((sample * gain * FULL_SCALE).roundToInt().coerceIn(-32768, 32767).toShort())
            }
        }
        output.flip()
    }

    /** Surround sound keeps speech in the centre speaker, and a stereo mix in what both sides share. */
    private fun raiseVoice(voice: Float) {
        when (frame.size) {
            2, 4 -> {
                val shared = (frame[0] + frame[1]) / 2 * (voice - 1)
                frame[0] += shared
                frame[1] += shared
            }

            3, 5, 6, 7, 8 -> {
                frame[2] *= voice
            }
        }
    }

    private companion object {
        const val FULL_SCALE = 32768f

        /** About 1 dB below the loudest sample that fits. */
        const val CEILING = 0.89f
    }
}
