package com.sammykins.player.plex

import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.util.UUID

internal class HlsRequest(
    base: HttpUrl,
    client: String,
    title: String,
    index: Int,
    val width: Int,
    val height: Int,
    kbps: Int,
    val audio: Long? = null,
) {
    val session = UUID.randomUUID().toString()
    val endpoint = requireNotNull(base.resolve("/video/:/transcode/universal/"))
    val start =
        requireNotNull(endpoint.resolve("start.m3u8"))
            .newBuilder()
            .addQueryParameter("path", "/library/metadata/$title")
            .addQueryParameter("mediaIndex", index.toString())
            .addQueryParameter("partIndex", "0")
            .addQueryParameter("session", session)
            .addQueryParameter("transcodeSessionId", session)
            .addQueryParameter("protocol", "hls")
            .addQueryParameter("location", "wan")
            .addQueryParameter("directPlay", "0")
            .addQueryParameter("directStream", "0")
            .addQueryParameter("videoResolution", "${width}x$height")
            .addQueryParameter("maxVideoBitrate", kbps.toString())
            .addQueryParameter("videoBitrate", kbps.toString())
            .apply {
                if (audio != null) {
                    addQueryParameter("audioStreamID", audio.toString())
                    addQueryParameter("subtitleStreamID", "-1")
                    addQueryParameter("subtitles", "none")
                }
            }.addQueryParameter("videoQuality", "100")
            .addQueryParameter("audioChannelCount", "2")
            .addQueryParameter("hasMDE", "1")
            .addQueryParameter("offset", "0")
            .addQueryParameter("X-Plex-Client-Identifier", client)
            .addQueryParameter("X-Plex-Platform", "Chrome")
            .addQueryParameter("X-Plex-Client-Profile-Name", "Chrome")
            .build()
    val decision = start.newBuilder().encodedPath("/video/:/transcode/universal/decision").build()

    fun accepts(calls: Call.Factory): Boolean {
        val result =
            calls
                .newCall(Request.Builder().url(decision).build())
                .read()
                .jsonObject["MediaContainer"]
                ?.jsonObject
                ?: return false
        if (result.text("transcodeDecisionCode") != "1001") return false
        val streams =
            result
                .rows("Metadata")
                .flatMap {
                    it.rows("Media")
                }.flatMap { it.rows("Part") }
                .flatMap { it.rows("Stream") }
        return streams.any { it.text("streamType") == "1" && it.text("decision") == "transcode" } &&
            streams.any {
                it.text("streamType") == "2" && it.text("id") == audio.toString() &&
                    it.text("decision") in setOf("copy", "transcode")
            }
    }
}

/** One explicitly requested, seekable conversion. Never expose the server manifest to the TV. */
class CastConversion internal constructor(
    private val calls: Call.Factory,
    request: HlsRequest,
) : Closeable {
    private val endpoint = request.endpoint
    private val session = request.session
    val playlist: String
    val segments: Map<String, HttpUrl>
    val variant: HttpUrl

    init {
        var ready = false
        try {
            if (request.audio != null) {
                if (!request.accepts(calls)) throw ConversionRefused()
            } else {
                calls.newCall(Request.Builder().url(request.decision).build()).execute().use {
                    if (!it.isSuccessful) throw ConversionRefused()
                }
            }
            val master = manifest(request.start)
            val size =
                RESOLUTION
                    .find(master.firstOrNull { it.startsWith("#EXT-X-STREAM-INF:") }.orEmpty())
                    ?.groupValues ?: throw ConversionRefused()
            if (size[1].toInt() > request.width || size[2].toInt() > request.height) throw ConversionRefused()
            val path = "session/$session/base/index.m3u8"
            if (path !in master) throw ConversionRefused()
            variant = requireNotNull(endpoint.resolve(path))
            val files = mutableMapOf<String, HttpUrl>()
            // Only numeric TS names and timing tags may cross the relay, never arbitrary URIs or metadata.
            playlist =
                buildString {
                    for (line in manifest(variant)) {
                        when {
                            line == "#EXTM3U" || line == "#EXT-X-ENDLIST" || TIMING.matches(line) -> {
                                appendLine(line)
                            }

                            DURATION.matches(line.substringBefore(',')) -> {
                                appendLine("${line.substringBefore(',')},")
                            }

                            SEGMENT.matches(line) -> {
                                files[line] = requireNotNull(variant.resolve(line))
                                appendLine(line)
                            }

                            line.isBlank() || line.startsWith("#EXT-X-ALLOW-CACHE:") -> {
                                continue
                            }

                            else -> {
                                throw ConversionRefused()
                            }
                        }
                    }
                }
            if (files.isEmpty() || !playlist.endsWith("#EXT-X-ENDLIST\n")) throw ConversionRefused()
            segments = files
            ready = true
        } finally {
            if (!ready) close()
        }
    }

    private fun manifest(url: HttpUrl): List<String> =
        calls.newCall(Request.Builder().url(url).build()).execute().use {
            if (!it.isSuccessful || it.body.source().request(2_097_153)) throw ConversionRefused()
            it.body
                .string()
                .lines()
                .also { lines -> if (lines.firstOrNull() != "#EXTM3U") throw ConversionRefused() }
        }

    override fun close() {
        val stop = requireNotNull(endpoint.resolve("stop?session=$session"))
        calls.newCall(Request.Builder().url(stop).build()).enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) = Unit

                override fun onResponse(
                    call: Call,
                    response: Response,
                ) = response.close()
            },
        )
    }
}

private val RESOLUTION = Regex("RESOLUTION=([0-9]{1,5})x([0-9]{1,5})")
private val SEGMENT = Regex("[0-9]{1,12}\\.ts")
private val TIMING = Regex("#EXT-X-(TARGETDURATION|MEDIA-SEQUENCE|VERSION):[0-9]+")
private val DURATION = Regex("#EXTINF:[0-9]+(?:\\.[0-9]+)?")
