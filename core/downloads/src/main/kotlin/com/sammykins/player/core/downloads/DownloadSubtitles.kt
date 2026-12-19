package com.sammykins.player.core.downloads

import com.sammykins.player.model.Sidecar
import com.sammykins.player.model.SubtitleSource
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.coroutines.coroutineContext

private fun Path.subtitleDirectory() = resolveSibling("${fileName.toString().removeSuffix(".original")}.subtitles")

internal fun Path.deleteSubtitles() = subtitleDirectory().toFile().deleteRecursively()

/** The video rename publishes the manifest too. Never reuse companions from an interrupted transfer. */
internal suspend fun Path.saveSubtitles(subtitles: List<SubtitleSource>) {
    if (!deleteSubtitles()) throw IOException("Couldn't clear saved subtitles")
    val directory = subtitleDirectory()
    val manifest = JSONArray()
    try {
        for (subtitle in subtitles) {
            coroutineContext.ensureActive()
            val data = subtitle.read() ?: continue
            val track = subtitle.track
            Files.createDirectories(directory)
            Files.write(directory.resolve("${manifest.length()}.text"), data)
            manifest.put(
                JSONObject()
                    .put("id", track.id)
                    .put("format", track.format.name)
                    .put("language", track.language)
                    .put("label", track.label)
                    .put("forced", track.forced)
                    .put("sdh", track.sdh)
                    .put("size", data.size),
            )
        }
        if (manifest.length() > 0) directory.resolve("tracks.json").toFile().writeText(manifest.toString())
    } catch (_: IOException) {
        // A full card should not cost the viewer the already verified video.
        deleteSubtitles()
    }
}

fun DownloadState.Ready.subtitles(): List<SubtitleSource> {
    val directory = file.subtitleDirectory()
    val manifest =
        try {
            JSONArray(directory.resolve("tracks.json").toFile().readText())
        } catch (_: IOException) {
            return emptyList()
        } catch (_: JSONException) {
            return emptyList()
        }
    return (0 until manifest.length()).mapNotNull { index ->
        val row = manifest.optJSONObject(index) ?: return@mapNotNull null
        // Jellyfin stream indexes start at zero. Missing IDs must not alias that track.
        val id =
            row
                .opt("id")
                ?.toString()
                ?.toLongOrNull()
                ?.takeIf { it >= 0 } ?: return@mapNotNull null
        val format = Sidecar.Format.entries.find { it.name == row.opt("format") } ?: return@mapNotNull null
        val size = row.optInt("size")
        val text = directory.resolve("$index.text").toFile()
        if (size !in 1..SubtitleSource.MAX_BYTES || !text.isFile ||
            text.length() != size.toLong()
        ) {
            return@mapNotNull null
        }
        val track =
            Sidecar(
                id,
                format,
                row.opt("language") as? String,
                row.opt("label") as? String,
                row.optBoolean("forced"),
                row.optBoolean("sdh"),
            )
        SubtitleSource(track) { text.readBytes().takeIf { it.size == size } }
    }
}
