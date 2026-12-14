package com.sammykins.player.playback

import android.content.Context
import android.hardware.display.HdrConversionMode
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.view.Display
import android.view.Display.HdrCapabilities
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlayer
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.VideoFormat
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
    val file: VideoFormat? = null,
    val inputTransfer: String? = null,
    val decoder: VideoDecoder? = null,
    val screen: ScreenStats? = null,
    val videoRetry: Boolean = false,
) {
    enum class Source { Network, Offline }

    enum class Fallback { VideoDecoderError, DolbyVisionNotAdvertised, BaseReasonUnknown, DecoderOutputsSdr }

    val fallback: Fallback? get() {
        if (videoRetry) return Fallback.VideoDecoderError
        if (inputTransfer in listOf("PQ", "HLG") && decoder?.outputTransfer == "SDR") return Fallback.DecoderOutputsSdr
        val dv = range as? DynamicRange.DolbyVision ?: return null
        val compatible =
            when (dv.profile) {
                7, 8 -> decoder?.mime == MediaFormat.MIMETYPE_VIDEO_HEVC
                9 -> decoder?.mime == MediaFormat.MIMETYPE_VIDEO_AVC
                else -> false
            }
        if (!compatible) return null
        return if (screen?.hdrTypes?.contains("Dolby Vision") == false) {
            Fallback.DolbyVisionNotAdvertised
        } else {
            Fallback.BaseReasonUnknown
        }
    }
}

data class VideoDecoder(
    val name: String,
    val mime: String?,
    val outputTransfer: String? = null,
)

data class ScreenStats(
    val width: Int,
    val height: Int,
    val hdrTypes: List<String>?,
    val conversionPolicy: String?,
    val hdrSdrRatio: Float?,
)

internal fun Int.transferName(): String? =
    when (this) {
        MediaFormat.COLOR_TRANSFER_ST2084 -> "PQ"
        MediaFormat.COLOR_TRANSFER_HLG -> "HLG"
        MediaFormat.COLOR_TRANSFER_SDR_VIDEO -> "SDR"
        MediaFormat.COLOR_TRANSFER_LINEAR -> "Linear"
        else -> null
    }

@Suppress("DEPRECATION") // Individual modes expose HDR types only from API 34.
private fun Context.screenStats(display: Display): ScreenStats? {
    if (!display.isValid) return null
    val mode = display.mode
    val types = if (Build.VERSION.SDK_INT >= 34) mode.supportedHdrTypes else display.hdrCapabilities?.supportedHdrTypes
    return ScreenStats(
        mode.physicalWidth,
        mode.physicalHeight,
        types?.map {
            when (it) {
                HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
                HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
                HdrCapabilities.HDR_TYPE_HLG -> "HLG"
                HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"
                else -> "Other HDR"
            }
        },
        when (conversionMode()) {
            HdrConversionMode.HDR_CONVERSION_PASSTHROUGH -> "Passthrough"
            HdrConversionMode.HDR_CONVERSION_SYSTEM -> "System"
            HdrConversionMode.HDR_CONVERSION_FORCE -> "Forced"
            HdrConversionMode.HDR_CONVERSION_UNSUPPORTED -> "Unsupported"
            else -> null
        },
        if (Build.VERSION.SDK_INT >= 34 && display.isHdrSdrRatioAvailable) {
            display.hdrSdrRatio.takeIf { it.isFinite() && it >= 1f }
        } else {
            null
        },
    )
}

/** Collect on the player thread only while visible. Each collector starts with a fresh frame baseline. */
@OptIn(UnstableApi::class)
internal fun ExoPlayer.playbackStats(
    context: Context,
    display: () -> Display?,
    file: () -> VideoFormat?,
    decoder: () -> VideoDecoder?,
    videoRetry: () -> Boolean,
) = flow {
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
                file = file(),
                inputTransfer = video?.colorInfo?.colorTransfer?.transferName(),
                decoder = decoder(),
                screen = display()?.let { context.screenStats(it) },
                videoRetry = videoRetry(),
            ),
        )
        delay(1000)
    }
}
