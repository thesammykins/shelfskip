package com.sammykins.player.jellyfin

import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.StreamLimit
import com.sammykins.player.model.SubtitleSource
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

class SourceRefused internal constructor(
    message: String,
) : IOException(message)

/** Resolve again at play time. A server can withdraw direct play or change the available sources. */
fun Jellyfin.open(
    part: MediaPart,
    startMs: Long,
): JellyfinPlayback {
    val item = requireNotNull(part.titleId)
    val info =
        post(
            "Items/$item/PlaybackInfo",
            buildJsonObject {
                put("MediaSourceId", part.id)
                put("StartTimeTicks", startMs * TICKS_PER_MS)
                put("EnableDirectPlay", true)
                put("EnableDirectStream", false)
                put("EnableTranscoding", false)
            },
        )
    val source =
        info.rows("MediaSources").firstOrNull {
            it.text("Id") == part.id && it.text("SupportsDirectPlay") == "true" && it.text("RequiresOpening") != "true"
        } ?: throw SourceRefused("Jellyfin cannot play this original")
    return JellyfinPlayback(this, source.part(item, part.originalLanguage), info.required("PlaySessionId"))
}

/** PlaybackInfo negotiates only. No playlist is fetched until the viewer picks this limit. */
fun Jellyfin.convert(
    part: MediaPart,
    limit: StreamLimit,
    audio: Long,
): JellyfinPlayback {
    val item = requireNotNull(part.titleId)
    val profile =
        buildJsonObject {
            put("Type", "Video")
            put("Context", "Streaming")
            put("Protocol", "hls")
            put("Container", "ts")
            put("VideoCodec", "h264")
            put("AudioCodec", "aac")
            put("MaxAudioChannels", "2")
        }
    val info =
        post(
            "Items/$item/PlaybackInfo",
            buildJsonObject {
                put("MediaSourceId", part.id)
                put("AudioStreamIndex", audio)
                put("SubtitleStreamIndex", -1)
                put("EnableDirectPlay", false)
                put("EnableDirectStream", false)
                put("EnableTranscoding", true)
                put("AllowVideoStreamCopy", false)
                put("MaxStreamingBitrate", limit.kbps * 1000)
                put(
                    "DeviceProfile",
                    buildJsonObject {
                        put("MaxStreamingBitrate", limit.kbps * 1000)
                        put("TranscodingProfiles", buildJsonArray { add(profile) })
                    },
                )
            },
        )
    val source =
        info.rows("MediaSources").singleOrNull {
            it.text("Id") == part.id && it.text("SupportsTranscoding") == "true" && it.text("RequiresOpening") != "true"
        } ?: throw SourceRefused("Jellyfin cannot convert this file")
    val session = info.required("PlaySessionId")
    val path = source.required("TranscodingUrl")
    val master = url("Videos/$item/master.m3u8")
    // PlaybackInfo may hyphenate a GUID that the catalogue returned without separators.
    val resource = path.substringBefore('?').replace("-", "")
    require(resource.endsWith("/Videos/${item.replace("-", "")}/master.m3u8", ignoreCase = true))
    // Keep the configured origin and base path. Authentication belongs to the connection, not the URL.
    val parameters = master.newBuilder().encodedQuery(path.substringAfter('?', "")).build()
    val stream =
        master
            .newBuilder()
            .apply {
                for (key in parameters.queryParameterNames) {
                    when (key.lowercase()) {
                        "api_key", "apikey", "token", "maxwidth", "maxheight", "videobitrate", "allowvideostreamcopy",
                        "audiostreamindex", "subtitlestreamindex", "playsessionid", "mediasourceid", "starttimeticks",
                        -> continue
                    }
                    addQueryParameter(key, parameters.queryParameter(key))
                }
                addQueryParameter("MediaSourceId", part.id)
                addQueryParameter("PlaySessionId", session)
                addQueryParameter("AudioStreamIndex", audio.toString())
                addQueryParameter("SubtitleStreamIndex", "-1")
                addQueryParameter("AllowVideoStreamCopy", "false")
                addQueryParameter("VideoBitRate", (limit.kbps * 1000 - 192000).toString())
                addQueryParameter("MaxWidth", limit.width.toString())
                addQueryParameter("MaxHeight", limit.height.toString())
            }.build()
    return JellyfinPlayback(this, part, session, stream)
}

fun Jellyfin.subtitles(part: MediaPart): List<SubtitleSource> {
    val item = requireNotNull(part.titleId)
    return part.sidecars.map { track ->
        SubtitleSource(track) {
            val path = "Videos/$item/${part.id}/Subtitles/${track.id}/Stream.vtt"
            calls.newCall(Request.Builder().url(url(path)).build()).execute().use {
                if (it.isSuccessful) it.peekBody(SubtitleSource.MAX_BYTES + 1L).bytes() else null
            }
        }
    }
}

class JellyfinPlayback internal constructor(
    val server: Jellyfin,
    val part: MediaPart,
    private val session: String,
    private val converted: HttpUrl? = null,
) {
    private val item = requireNotNull(part.titleId)
    val url =
        converted
            ?: server.url(
                "Videos/$item/stream",
                "static" to "true",
                "mediaSourceId" to part.id,
                "playSessionId" to session,
            )
    val calls get() = server.calls
    val subtitles = server.subtitles(part)

    /** A prepared relay can be abandoned before the receiver reports its first position. */
    fun stopEncoding() {
        val device = converted?.queryParameter("DeviceId") ?: return
        val stop = server.url("Videos/ActiveEncodings", "deviceId" to device, "playSessionId" to session)
        calls
            .newCall(
                Request
                    .Builder()
                    .url(stop)
                    .delete()
                    .build(),
            ).enqueue(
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

    fun start(
        positionMs: Long,
        paused: Boolean = false,
    ) = report("", positionMs, paused)

    fun progress(
        positionMs: Long,
        paused: Boolean,
    ) = report("/Progress", positionMs, paused)

    fun stop(positionMs: Long) = report("/Stopped", positionMs, false)

    private fun report(
        event: String,
        positionMs: Long,
        paused: Boolean,
    ) {
        server.post(
            "Sessions/Playing$event",
            buildJsonObject {
                put("ItemId", item)
                put("MediaSourceId", part.id)
                put("PlaySessionId", session)
                put("PlayMethod", if (converted == null) "DirectPlay" else "Transcode")
                put("CanSeek", true)
                put("IsPaused", paused)
                put("PositionTicks", positionMs * TICKS_PER_MS)
            },
        )
    }
}
