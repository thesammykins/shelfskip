package com.sammykins.player.plex

import com.sammykins.player.model.DownloadQuality
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

class ConversionRefused : IOException()

class ConvertedMedia internal constructor(
    val body: InputStream,
    val bytes: Long,
    val width: Int,
    val height: Int,
    val durationMs: Long,
)

/** Static downloads only. Closing the returned stream releases exactly the item we added. */
class DownloadQueue internal constructor(
    private val base: HttpUrl,
    private val http: OkHttpClient,
) {
    suspend fun open(
        titleId: String,
        partId: String,
        quality: DownloadQuality,
    ): ConvertedMedia {
        require(quality != DownloadQuality.Original)
        val key = "/library/metadata/${titleId.toLongOrNull() ?: throw ConversionRefused()}"
        // Details merges copies and sorts by resolution. Plex expects the original server index.
        val versions =
            read(key)
                .rows("Metadata")
                .singleOrNull()
                ?.rows("Media")
                .orEmpty()
        val index = versions.indexOfFirst { it.rows("Part").singleOrNull()?.text("id") == partId }
        if (index < 0) throw ConversionRefused()
        val queue = read("/downloadQueue", post = true).id("DownloadQueue")
        val path = "/downloadQueue/$queue"
        val item =
            read(
                "$path/add",
                post = true,
                parameters =
                    mapOf(
                        "keys" to key,
                        "mediaIndex" to index.toString(),
                        "partIndex" to "0",
                        "directPlay" to "0",
                        "directStream" to "0",
                        "protocol" to "http",
                        "videoResolution" to "${quality.width}x${quality.height}",
                        "videoBitrate" to quality.kbps.toString(),
                    ),
            ).id("AddedQueueItems")
        val record = "$path/items/$item"
        var handedOff = false
        try {
            awaitAvailable(record)
            val result = "$path/item/$item"
            val part =
                read("$result/decision")
                    .rows("Metadata")
                    .singleOrNull()
                    ?.rows("Media")
                    ?.singleOrNull { it.text("selected") == "true" }
                    ?.rows("Part")
                    ?.singleOrNull()
                    ?: throw ConversionRefused()
            val width = part.text("width")?.toIntOrNull() ?: throw ConversionRefused()
            val height = part.text("height")?.toIntOrNull() ?: throw ConversionRefused()
            val duration = part.text("duration")?.toLongOrNull() ?: throw ConversionRefused()
            if (part.text("id") != partId || duration <= 0) throw ConversionRefused()
            if (width !in 1..quality.width || height !in 1..quality.height) throw ConversionRefused()
            if (part.rows("Stream").none { it.text("streamType") == "1" && it.text("decision") == "transcode" }) {
                throw ConversionRefused()
            }
            val request =
                Request
                    .Builder()
                    .url(
                        requireNotNull(base.resolve("$result/media")),
                    ).header("Accept-Encoding", "identity")
                    .build()
            val response = http.newCall(request).execute()
            val bytes = response.body.contentLength()
            if (response.code != 200 || bytes <= 0 || response.header("Content-Range") != null ||
                response.header("Content-Encoding", "identity") != "identity"
            ) {
                response.close()
                // Retrying a successful but unverifiable response would re-encode the whole title.
                if (response.isSuccessful) throw ConversionRefused()
                throw PlexHttpException(response.code)
            }
            val stream =
                object : FilterInputStream(response.body.byteStream()) {
                    override fun close() {
                        try {
                            super.close()
                        } finally {
                            remove(record)
                        }
                    }
                }
            handedOff = true
            return ConvertedMedia(stream, bytes, width, height, duration)
        } finally {
            if (!handedOff) remove(record)
        }
    }

    private suspend fun awaitAvailable(record: String) {
        repeat(1440) {
            when (read(record).rows("DownloadQueueItem").singleOrNull()?.text("status")) {
                "available" -> return
                "pending", "queued", "deciding", "processing", "waiting" -> delay(5000)
                else -> throw ConversionRefused()
            }
        }
        throw ConversionRefused()
    }

    private fun JsonObject.id(field: String) =
        rows(field).singleOrNull()?.text("id")?.toLongOrNull() ?: throw ConversionRefused()

    private fun read(
        path: String,
        post: Boolean = false,
        parameters: Map<String, String> = emptyMap(),
    ): JsonObject {
        val url = requireNotNull(base.resolve(path)).newBuilder()
        parameters.forEach { (key, value) -> url.addQueryParameter(key, value) }
        val request =
            Request
                .Builder()
                .url(
                    url.build(),
                ).header("X-Plex-Platform", "Android")
                .header("X-Plex-Client-Profile-Name", "Android")
        if (post) request.post(ByteArray(0).toRequestBody())
        return try {
            http.read(request.build()).jsonObject["MediaContainer"]?.jsonObject ?: throw ConversionRefused()
        } catch (_: IllegalArgumentException) {
            throw ConversionRefused()
        }
    }

    private fun remove(record: String) {
        val request =
            Request
                .Builder()
                .url(requireNotNull(base.resolve(record)))
                .delete()
                .build()
        try {
            http.newCall(request).execute().close()
        } catch (_: IOException) {
            // Losing the network during cleanup doesn't invalidate a complete local file.
        }
    }
}
