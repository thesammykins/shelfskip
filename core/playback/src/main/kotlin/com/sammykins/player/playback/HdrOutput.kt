package com.sammykins.player.playback

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.HdrConversionMode
import android.os.Build
import android.view.Display
import android.view.Display.HdrCapabilities
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.RangeSupport
import com.sammykins.player.model.VideoFormat

internal fun Context.conversionMode(): Int? =
    if (Build.VERSION.SDK_INT >= 34) {
        runCatching { getSystemService(DisplayManager::class.java).hdrConversionMode.conversionMode }.getOrNull()
    } else {
        null
    }

internal fun DynamicRange.support(
    types: IntArray?,
    conversion: Int?,
): RangeSupport {
    if (types == null) return RangeSupport.Unknown
    val hdr =
        when (this) {
            DynamicRange.Sdr -> return RangeSupport.Native
            DynamicRange.Hdr10 -> HdrCapabilities.HDR_TYPE_HDR10
            DynamicRange.Hlg -> HdrCapabilities.HDR_TYPE_HLG
            is DynamicRange.DolbyVision -> HdrCapabilities.HDR_TYPE_DOLBY_VISION
        }
    if (hdr in types) return RangeSupport.Native
    if (this is DynamicRange.DolbyVision && profile != 5 && base == null) return RangeSupport.Unknown
    return when (conversion) {
        HdrConversionMode.HDR_CONVERSION_PASSTHROUGH,
        HdrConversionMode.HDR_CONVERSION_UNSUPPORTED,
        -> RangeSupport.Unsupported

        HdrConversionMode.HDR_CONVERSION_SYSTEM, HdrConversionMode.HDR_CONVERSION_FORCE -> RangeSupport.Converted

        else -> RangeSupport.Unknown
    }
}

// Horizon composites activity panels onto the headset display. The panel itself advertises no HDR modes.
@RequiresApi(34)
private fun Context.outputHdrTypes(): IntArray {
    val panel = display
    val types = panel.mode.supportedHdrTypes
    if (types.isEmpty() && panel.displayId != Display.DEFAULT_DISPLAY &&
        packageManager.hasSystemFeature("oculus.hardware.standalone_vr")
    ) {
        return getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.mode?.supportedHdrTypes
            ?: types
    }
    return types
}

/** Predict the attached display's output, without starting a decoder. */
fun Context.screenOutput(format: VideoFormat): String {
    if (Build.VERSION.SDK_INT < 30) return "Uses this screen’s display mode"
    val mode = display.mode
    val resolution = "${mode.physicalWidth} × ${mode.physicalHeight}"
    val range = format.range
    if (Build.VERSION.SDK_INT < 34 || range == null) return "$resolution on this screen"
    val types = outputHdrTypes()
    val output = range.outputSupport(types, conversionMode())
    if (output == RangeSupport.Unsupported) return "Can’t be shown correctly on this screen"
    return if (range == DynamicRange.Sdr || (types.isEmpty() && output != RangeSupport.Unknown)) {
        "$resolution SDR on this screen"
    } else {
        "$resolution on this screen"
    }
}

/** Media3 reports the source format even when the renderer uses the compatible base layer. */
@OptIn(UnstableApi::class)
internal fun Format.sourceRange(): DynamicRange? {
    val transfer =
        when (colorInfo?.colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> DynamicRange.Hdr10
            C.COLOR_TRANSFER_HLG -> DynamicRange.Hlg
            C.COLOR_TRANSFER_SDR -> DynamicRange.Sdr
            else -> null
        }
    if (sampleMimeType != MimeTypes.VIDEO_DOLBY_VISION) return transfer
    val profile = codecs?.split('.')?.getOrNull(1)?.toIntOrNull()
    val base =
        when (profile) {
            7 -> DynamicRange.Hdr10
            8 -> transfer
            9 -> DynamicRange.Sdr
            else -> null
        }
    return DynamicRange.DolbyVision(profile, base)
}

internal fun DynamicRange?.isHdr() = this != null && this != DynamicRange.Sdr

/** An unknown base or conversion path isn't grounds for stopping a supported track. */
internal fun Context.cannotOutput(range: DynamicRange?): Boolean {
    if (range == null || Build.VERSION.SDK_INT < 34) return false
    val types = outputHdrTypes()
    if (range.outputSupport(types, null) == RangeSupport.Native) return false
    return range.outputSupport(types, conversionMode()) == RangeSupport.Unsupported
}

private fun DynamicRange.outputSupport(
    types: IntArray,
    conversion: Int?,
): RangeSupport {
    val direct = support(types, conversion)
    if (direct == RangeSupport.Native || this !is DynamicRange.DolbyVision) return direct
    return base?.support(types, conversion) ?: direct
}
