package com.sammykins.player.playback

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.HdrConversionMode
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.view.Display
import com.sammykins.player.model.Decoding
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.PlaybackTarget
import com.sammykins.player.model.RangeSupport
import com.sammykins.player.model.Track
import com.sammykins.player.model.VideoFormat
import okhttp3.Call

/** Read the active mode, not the UI profile or the largest mode the TV advertises. */
fun Context.playbackTarget(
    display: Display?,
    calls: Call.Factory?,
): PlaybackTarget {
    val bandwidth = recentThroughput(calls)
    val mode =
        display?.takeIf { it.isValid }?.mode ?: return PlaybackTarget(decoding = ::decode, bandwidthKbps = bandwidth)
    val screen = VideoFormat(mode.physicalWidth, mode.physicalHeight, null, DynamicRange.Sdr).resolution

    @Suppress("DEPRECATION") // Before API 34 only the display, not its active mode, exposes HDR types.
    val types = if (Build.VERSION.SDK_INT >= 34) mode.supportedHdrTypes else display.hdrCapabilities?.supportedHdrTypes
    val conversion =
        if (Build.VERSION.SDK_INT >= 34) {
            runCatching { getSystemService(DisplayManager::class.java).hdrConversionMode.conversionMode }.getOrNull()
        } else {
            null
        }

    fun output(range: DynamicRange): RangeSupport {
        val accepted = range.hdrTypes()
        return when {
            range == DynamicRange.Sdr -> RangeSupport.Native

            types == null -> RangeSupport.Unknown

            types.any { it in accepted } -> RangeSupport.Native

            conversion == null -> RangeSupport.Unknown

            conversion == HdrConversionMode.HDR_CONVERSION_SYSTEM ||
                conversion == HdrConversionMode.HDR_CONVERSION_FORCE -> RangeSupport.Converted

            range is DynamicRange.DolbyVision && range.profile == 8 -> RangeSupport.Unknown

            else -> RangeSupport.Unsupported
        }
    }
    return PlaybackTarget(screen, ::output, ::decode, bandwidth)
}

private val hardware by lazy {
    runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder && it.isHardwareAccelerated }
    }.getOrNull()
}

private fun decode(video: Track.Video): Decoding {
    val decoders = hardware ?: return Decoding.Unknown
    val format = video.format
    if (format.width <= 0 || format.height <= 0) return Decoding.Unknown
    val dv = format.range as? DynamicRange.DolbyVision
    val mime =
        when (video.codec?.lowercase()) {
            "h264", "avc" -> MediaFormat.MIMETYPE_VIDEO_AVC
            "hevc", "h265" -> MediaFormat.MIMETYPE_VIDEO_HEVC
            "av1" -> MediaFormat.MIMETYPE_VIDEO_AV1
            "vp9" -> MediaFormat.MIMETYPE_VIDEO_VP9
            "vp8" -> MediaFormat.MIMETYPE_VIDEO_VP8
            "mpeg2video" -> MediaFormat.MIMETYPE_VIDEO_MPEG2
            else -> return Decoding.Unknown
        }

    fun supports(
        type: String,
        profile: Int?,
    ): Boolean {
        val request = MediaFormat.createVideoFormat(type, format.width, format.height)
        if (profile != null) request.setInteger(MediaFormat.KEY_PROFILE, profile)
        video.frameRate?.let { request.setFloat(MediaFormat.KEY_FRAME_RATE, it) }
        return decoders.any { type in it.supportedTypes && it.getCapabilitiesForType(type).isFormatSupported(request) }
    }
    return try {
        val tenBit = (format.bitDepth ?: 8) > 8 || format.range != DynamicRange.Sdr
        val profile =
            if (!tenBit) {
                null
            } else {
                when (mime) {
                    MediaFormat.MIMETYPE_VIDEO_AVC -> CodecProfileLevel.AVCProfileHigh10
                    MediaFormat.MIMETYPE_VIDEO_HEVC -> CodecProfileLevel.HEVCProfileMain10
                    MediaFormat.MIMETYPE_VIDEO_AV1 -> CodecProfileLevel.AV1ProfileMain10
                    MediaFormat.MIMETYPE_VIDEO_VP9 -> CodecProfileLevel.VP9Profile2
                    else -> null
                }
            }
        val dvProfile =
            when (dv?.profile) {
                5 -> CodecProfileLevel.DolbyVisionProfileDvheStn
                7 -> CodecProfileLevel.DolbyVisionProfileDvheDtb
                8 -> CodecProfileLevel.DolbyVisionProfileDvheSt
                else -> null
            }
        when {
            dv != null && supports(MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION, dvProfile) -> Decoding.Hardware
            dv?.profile == 5 -> Decoding.Fallback
            supports(mime, profile) -> Decoding.Hardware
            else -> Decoding.Fallback
        }
    } catch (_: RuntimeException) {
        // A vendor failing a capability query isn't evidence that the stream cannot play.
        Decoding.Unknown
    }
}
