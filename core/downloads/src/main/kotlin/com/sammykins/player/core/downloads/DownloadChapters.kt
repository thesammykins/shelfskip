package com.sammykins.player.core.downloads

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

data class DownloadChapter(
    val startMs: Long,
    val name: String?,
    val thumbnail: ByteArray?,
) {
    init {
        require(startMs >= 0)
    }
}

data class SavedChapter(
    val startMs: Long,
    val name: String?,
    val thumbnail: File?,
)

private fun Path.chapterDirectory(): Path = resolveSibling("${fileName.toString().removeSuffix(".original")}.chapters")

internal fun Path.deleteChapters(): Boolean = chapterDirectory().toFile().deleteRecursively()

internal fun Path.saveChapters(chapters: Sequence<DownloadChapter>) {
    if (!deleteChapters()) throw IOException("Couldn't clear saved chapters")
    val directory = chapterDirectory()
    val manifest = JSONArray()
    try {
        chapters.forEachIndexed { index, chapter ->
            Files.createDirectories(directory)
            chapter.thumbnail?.let { Files.write(directory.resolve("$index.image"), it) }
            manifest.put(
                JSONObject().put("startMs", chapter.startMs).put("name", chapter.name).put(
                    "hasThumbnail",
                    chapter.thumbnail != null,
                ),
            )
        }
        if (manifest.length() > 0) directory.resolve("chapters.json").toFile().writeText(manifest.toString())
    } catch (_: IOException) {
        // A full card should not cost the viewer the already verified video.
        deleteChapters()
    }
}

/** The rows saved beside a download. None when the file is missing or broken. */
internal fun Path.manifest(): JSONArray =
    try {
        JSONArray(toFile().readText())
    } catch (_: IOException) {
        JSONArray()
    } catch (_: JSONException) {
        JSONArray()
    }

/** Read off the main thread. Older downloads and media without chapters have no manifest. */
fun DownloadState.Ready.chapters(): List<SavedChapter> {
    val directory = file.chapterDirectory()
    val manifest = directory.resolve("chapters.json").manifest()
    return (0 until manifest.length())
        .mapNotNull { index ->
            val row = manifest.optJSONObject(index) ?: return@mapNotNull null
            val startMs = row.optLong("startMs", -1).takeIf { it >= 0 } ?: return@mapNotNull null
            val name = row.optString("name", "").takeIf(String::isNotBlank)
            val image = if (row.optBoolean("hasThumbnail")) directory.resolve("$index.image").toFile() else null
            SavedChapter(startMs, name, image)
        }.sortedBy(SavedChapter::startMs)
}
