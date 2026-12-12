package com.sammykins.player.playback

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.HdrConversionMode
import android.os.Build
import android.view.Display.HdrCapabilities
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.VideoFormat

/** Predict the attached display's output, without starting a decoder. Unknowns are left to playback. */
fun Context.screenOutput(format: VideoFormat): String {
    if (Build.VERSION.SDK_INT < 30) return "Uses this screen’s display mode"
    val mode = display.mode
    val range = format.range
    val types =
        when (range) {
            DynamicRange.Sdr -> {
                emptySet()
            }

            DynamicRange.Hdr10 -> {
                setOf(HdrCapabilities.HDR_TYPE_HDR10)
            }

            DynamicRange.Hlg -> {
                setOf(HdrCapabilities.HDR_TYPE_HLG)
            }

            is DynamicRange.DolbyVision -> {
                if (range.profile == 7) {
                    setOf(HdrCapabilities.HDR_TYPE_DOLBY_VISION, HdrCapabilities.HDR_TYPE_HDR10)
                } else {
                    setOf(HdrCapabilities.HDR_TYPE_DOLBY_VISION)
                }
            }
        }
    val resolution = "${mode.physicalWidth} × ${mode.physicalHeight}"
    if (Build.VERSION.SDK_INT < 34) return "$resolution on this screen"
    if (cannotOutput(types) && !(range is DynamicRange.DolbyVision && range.profile == 8)) {
        return "Can’t be shown correctly on this screen"
    }
    return if (mode.supportedHdrTypes.isEmpty() ||
        range == DynamicRange.Sdr
    ) {
        "$resolution SDR on this screen"
    } else {
        "$resolution on this screen"
    }
}

@OptIn(UnstableApi::class)
internal fun Format.hdrTypes(): Set<Int> {
    val types = mutableSetOf<Int>()
    if (sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION) {
        types.add(HdrCapabilities.HDR_TYPE_DOLBY_VISION)
        // Profile 5 has no backwards-compatible base layer, even when tagged PQ.
        if (codecs?.split('.')?.getOrNull(1)?.toIntOrNull() == 5) return types
    }
    if (colorInfo?.colorTransfer == C.COLOR_TRANSFER_ST2084) types.add(HdrCapabilities.HDR_TYPE_HDR10)
    if (colorInfo?.colorTransfer == C.COLOR_TRANSFER_HLG) types.add(HdrCapabilities.HDR_TYPE_HLG)
    return types
}

/** Unknown conversion support isn't grounds for a warning. Let the renderer try the original. */
internal fun Context.cannotOutput(types: Set<Int>): Boolean {
    if (types.isEmpty() || Build.VERSION.SDK_INT < 34) return false
    val display = display ?: return false
    if (display.mode.supportedHdrTypes.any { it in types }) return false
    val conversion = getSystemService(DisplayManager::class.java).hdrConversionMode.conversionMode
    return conversion == HdrConversionMode.HDR_CONVERSION_PASSTHROUGH ||
        conversion == HdrConversionMode.HDR_CONVERSION_UNSUPPORTED
}
