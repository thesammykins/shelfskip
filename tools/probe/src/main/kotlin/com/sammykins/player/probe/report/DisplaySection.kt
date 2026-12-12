package com.sammykins.player.probe.report

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import org.json.JSONObject

/**
 * Every display through [DisplayManager], the call the app will use to recognise glasses, with
 * its modes, HDR types and identity, plus the system's HDR conversion setting.
 */
internal fun displaySection(context: Context): JSONObject {
    val displayManager = context.getSystemService(DisplayManager::class.java)
    val section =
        JSONObject().put("displays", displayManager.displays.toList().toJsonArray { display(it) })
    if (Build.VERSION.SDK_INT >= 34) {
        val conversion = displayManager.hdrConversionMode
        section
            .put("hdrConversionMode", hdrConversionName(conversion.conversionMode))
            .put("hdrConversionPreferredType", hdrTypeName(conversion.preferredHdrOutputType))
    }
    return section
}

private fun display(display: Display): JSONObject {
    val mode = display.mode
    val json =
        JSONObject()
            .put("id", display.displayId)
            .put("name", display.name)
            .put("on", display.state == Display.STATE_ON)
            .put("flags", display.flags)
            .put("activeMode", mode(mode))
            .put("supportedModes", display.supportedModes.toList().toJsonArray(::mode))
            .put("isHdr", display.isHdr)
            .put("isWideColorGamut", display.isWideColorGamut)
            .put("hdrCapabilities", hdrCapabilities(display))
    if (Build.VERSION.SDK_INT >= 31) {
        json.put(
            "productInfo",
            display.deviceProductInfo?.let { info ->
                JSONObject()
                    .put("name", info.name)
                    .put("manufacturerPnpId", info.manufacturerPnpId)
                    .put("productId", info.productId)
                    .put("modelYear", info.modelYear)
                    .put("connectionToSinkType", sinkTypeName(info.connectionToSinkType))
            } ?: JSONObject.NULL,
        )
    }
    return json
}

private fun mode(mode: Display.Mode): JSONObject {
    val json =
        JSONObject()
            .put("id", mode.modeId)
            .put("width", mode.physicalWidth)
            .put("height", mode.physicalHeight)
            .put("refreshRate", mode.refreshRate.toDouble())
    if (Build.VERSION.SDK_INT >= 34) {
        json.put("hdrTypes", mode.supportedHdrTypes.toList().toJsonArray(::hdrTypeName))
    }
    return json
}

@Suppress("DEPRECATION") // The per-mode HDR types replace this on 34 and newer; both are reported.
private fun hdrCapabilities(display: Display): Any =
    display.hdrCapabilities?.let { caps ->
        JSONObject()
            .put("types", caps.supportedHdrTypes.toList().toJsonArray(::hdrTypeName))
            .put("maxLuminance", caps.desiredMaxLuminance.toDouble())
            .put("maxAverageLuminance", caps.desiredMaxAverageLuminance.toDouble())
            .put("minLuminance", caps.desiredMinLuminance.toDouble())
    } ?: JSONObject.NULL

private fun hdrTypeName(type: Int) =
    when (type) {
        Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"
        Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
        Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
        Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
        Display.HdrCapabilities.HDR_TYPE_INVALID -> "SDR"
        else -> "unknown $type"
    }

private fun hdrConversionName(mode: Int) =
    when (mode) {
        android.hardware.display.HdrConversionMode.HDR_CONVERSION_PASSTHROUGH -> "passthrough"
        android.hardware.display.HdrConversionMode.HDR_CONVERSION_SYSTEM -> "system"
        android.hardware.display.HdrConversionMode.HDR_CONVERSION_FORCE -> "force"
        else -> "unknown $mode"
    }

private fun sinkTypeName(type: Int) =
    when (type) {
        android.hardware.display.DeviceProductInfo.CONNECTION_TO_SINK_BUILT_IN -> "built in"
        android.hardware.display.DeviceProductInfo.CONNECTION_TO_SINK_DIRECT -> "direct"
        android.hardware.display.DeviceProductInfo.CONNECTION_TO_SINK_TRANSITIVE -> "transitive"
        else -> "unknown $type"
    }
