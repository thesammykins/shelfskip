package com.sammykins.player.jellyfin

import com.sammykins.player.model.Chapter
import com.sammykins.player.model.Marker
import com.sammykins.player.model.MediaPart
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

private val introName =
    Regex("intro|opening( credits| titles| theme| song)?|op|title sequence", RegexOption.IGNORE_CASE)
private val creditsName =
    Regex("(end |closing )?credits|end titles|outro|ending( theme| song)?|ed", RegexOption.IGNORE_CASE)

// The player hides Skip in the last second. A shorter segment must not suppress a usable chapter.
private const val MIN_REMAINING_MS = 1_000L

/** Resolve the playing file only. A merged episode can have different edits in different libraries. */
fun Jellyfin.skipMarkers(
    part: MediaPart,
    chapters: List<Chapter>,
    durationMs: Long,
): List<Marker> {
    val item = part.titleId ?: return emptyList()
    val duration = minOf(part.durationMs ?: durationMs, durationMs)
    if (duration <= 0) return emptyList()
    val segments =
        mediaSegments(item)
            .mapNotNull { it.segment(item, duration) }
            .sortedWith(compareBy({ it.startMs }, { it.endMs }, { it is Marker.Credits }))
    // Multiple providers may describe the same stretch. Never chain overlapping skips or extend a seek.
    val markers = mutableListOf<Marker>()
    for (segment in segments) {
        if (segment.startMs >= (markers.lastOrNull()?.endMs ?: 0)) markers += segment
    }
    for ((index, chapter) in chapters.withIndex()) {
        val name = chapter.name?.trim() ?: continue
        val start = chapter.startMs
        val end = chapters.getOrNull(index + 1)?.startMs ?: duration
        if (chapters.getOrNull(index - 1)?.startMs == start || end - start <= MIN_REMAINING_MS ||
            end > duration
        ) {
            continue
        }
        if (markers.any { start < it.endMs && end > it.startMs }) continue
        if (start < duration / 3 && end <= duration / 2 && name.matches(introName) &&
            markers.none { it is Marker.Intro }
        ) {
            markers += Marker.Intro(start, end)
        } else if (start > duration / 2 && name.matches(creditsName) && markers.none { it is Marker.Credits }) {
            markers += Marker.Credits(start, end, final = end == duration)
        }
    }
    return markers.sortedBy { it.startMs }
}

private fun JsonObject.segment(
    item: String,
    duration: Long,
): Marker? {
    if ("ItemId" in this) {
        val owner = (get("ItemId") as? JsonPrimitive)?.contentOrNull ?: return null
        if (!owner.replace("-", "").equals(item.replace("-", ""), ignoreCase = true)) return null
    }
    val start = positionMs("StartTicks") ?: return null
    val end = positionMs("EndTicks") ?: return null
    if (end - start <= MIN_REMAINING_MS || end > duration) return null
    return when ((get("Type") as? JsonPrimitive)?.contentOrNull) {
        "Intro" -> if (end < duration) Marker.Intro(start, end) else null
        "Outro" -> if (start > 0) Marker.Credits(start, end, final = end == duration) else null
        else -> null
    }
}

// Optional since Jellyfin 10.10. A slow provider, an old server or an invalid reply leaves chapters usable.
private fun Jellyfin.mediaSegments(item: String): List<JsonObject> {
    val call = calls.newCall(Request.Builder().url(url("MediaSegments/$item")).build())
    call.timeout().timeout(2, TimeUnit.SECONDS)
    return try {
        call.execute().use { response ->
            if (!response.isSuccessful || response.body.source().request(1_048_577)) return emptyList()
            val result = Json.parseToJsonElement(response.body.string()) as? JsonObject
            (result?.get("Items") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        }
    } catch (_: IOException) {
        emptyList()
    } catch (_: SerializationException) {
        emptyList()
    }
}
