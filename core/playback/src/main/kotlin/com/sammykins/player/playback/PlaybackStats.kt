package com.sammykins.player.playback

import android.os.SystemClock
import android.view.Display.HdrCapabilities
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlayer
import com.sammykins.player.model.DynamicRange
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow

data class PlaybackStats(
    val source: Source?,
    val videoCodec: String?,
    val width: Int?,
    val height: Int?,
    val range: DynamicRange?,
    val nominalFps: Float?,
    val averageVideoBitsPerSecond: Int?,
    val renderedFps: Float?,
    val droppedFrames: Int?,
    val bufferedMs: Long,
) {
    enum class Source { Network, Offline }
}

/** Collect on the player thread only while visible. Each collector starts with a fresh frame baseline. */
@OptIn(UnstableApi::class)
internal fun ExoPlayer.playbackStats() =
    flow {
        var previous: DecoderCounters? = null
        var frames = 0
        var time = 0L
        while (true) {
            val video = videoFormat
            val counters = videoDecoderCounters
            counters?.ensureUpdated()
            val now = SystemClock.elapsedRealtime()
            val rendered = counters?.renderedOutputBufferCount
            val fps =
                if (rendered != null && counters === previous && rendered >= frames && now > time) {
                    (rendered - frames) * 1000f / (now - time)
                } else {
                    null
                }
            previous = counters
            frames = rendered ?: 0
            time = now
            emit(
                PlaybackStats(
                    source =
                        when (currentMediaItem?.localConfiguration?.uri?.scheme) {
                            "file" -> PlaybackStats.Source.Offline
                            "http", "https" -> PlaybackStats.Source.Network
                            else -> null
                        },
                    videoCodec =
                        when (video?.sampleMimeType) {
                            MimeTypes.VIDEO_H264 -> "H.264"
                            MimeTypes.VIDEO_H265 -> "HEVC"
                            MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
                            MimeTypes.VIDEO_AV1 -> "AV1"
                            MimeTypes.VIDEO_VP9 -> "VP9"
                            MimeTypes.VIDEO_VP8 -> "VP8"
                            MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
                            MimeTypes.VIDEO_MP4V -> "MPEG-4"
                            else -> null
                        },
                    width = video?.width?.takeIf { it > 0 },
                    height = video?.height?.takeIf { it > 0 },
                    range = video?.sourceRange(),
                    nominalFps = video?.frameRate?.takeIf { it.isFinite() && it > 0 },
                    averageVideoBitsPerSecond = video?.averageBitrate?.takeIf { it > 0 },
                    renderedFps = fps,
                    droppedFrames = counters?.droppedBufferCount,
                    bufferedMs = totalBufferedDuration,
                ),
            )
            delay(1000)
        }
    }

@OptIn(UnstableApi::class)
private fun Format.sourceRange(): DynamicRange? =
    when (hdrTypes().firstOrNull()) {
        HdrCapabilities.HDR_TYPE_DOLBY_VISION -> {
            val profile = codecs?.split('.')?.getOrNull(1)?.toIntOrNull()
            DynamicRange.DolbyVision(profile)
        }

        HdrCapabilities.HDR_TYPE_HDR10 -> {
            DynamicRange.Hdr10
        }

        HdrCapabilities.HDR_TYPE_HLG -> {
            DynamicRange.Hlg
        }

        else -> {
            if (colorInfo?.colorTransfer == C.COLOR_TRANSFER_SDR) DynamicRange.Sdr else null
        }
    }
