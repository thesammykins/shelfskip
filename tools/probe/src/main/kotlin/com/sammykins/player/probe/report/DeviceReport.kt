package com.sammykins.player.probe.report

import android.content.Context
import org.json.JSONObject

/**
 * Everything the app itself can learn about the device, one section per question in the device
 * report. A section that throws records its error, so one failure never hides the others.
 */
internal fun deviceReport(context: Context): JSONObject {
    val sections =
        mapOf(
            "system" to { systemSection(context) },
            "displays" to { displaySection(context) },
            "decoders" to { decoderSection() },
            "audio" to { audioSection(context) },
            "storage" to { storageSection(context) },
            "blur" to { blurSection(context) },
        )
    val report = JSONObject().put("generatedAtMillis", System.currentTimeMillis())
    sections.forEach { (name, read) ->
        report.put(name, runCatching(read).getOrElse { JSONObject().put("error", it.toString()) })
    }
    return report
}

internal fun <T> Iterable<T>.toJsonArray(transform: (T) -> Any?) = org.json.JSONArray(map(transform))
