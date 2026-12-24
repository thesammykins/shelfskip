package com.sammykins.player.plex

import com.sammykins.player.model.DirectStream
import com.sammykins.player.model.StreamLimit
import com.sammykins.player.model.StreamProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
    val profile: StreamProfile,
    private val audio: Long,
    private val subtitle: Long? = null,
    joined: Boolean = false,
) {
    init {
        require(subtitle == null || profile is StreamLimit)
        require(profile !is DirectStream || profile.audio.id == audio)
    }

    val session = UUID.randomUUID().toString()
    val endpoint = requireNotNull(base.resolve("/video/:/transcode/universal/"))
    val start =
        requireNotNull(endpoint.resolve("start.m3u8"))
            .newBuilder()
            .addQueryParameter("path", "/library/metadata/$title")
            .addQueryParameter("mediaIndex", index.toString())
            // -1 joins the files of a split film.
            .addQueryParameter("partIndex", if (joined) "-1" else "0")
            .addQueryParameter("session", session)
            .addQueryParameter("transcodeSessionId", session)
            // Without a playback session, even a menu decision replaces this client's active conversion.
            .addQueryParameter("X-Plex-Session-Identifier", session)
            .addQueryParameter("protocol", "hls")
            .addQueryParameter("location", "wan")
            .addQueryParameter("directPlay", "0")
            .apply {
                when (profile) {
                    is StreamLimit -> {
                        addQueryParameter("directStream", "0")
                        addQueryParameter("videoResolution", "${profile.width}x${profile.height}")
                        addQueryParameter("maxVideoBitrate", profile.kbps.toString())
                        addQueryParameter("videoBitrate", profile.kbps.toString())
                        addQueryParameter("audioChannelCount", "2")
                        addQueryParameter("X-Plex-Client-Profile-Name", "Chrome")
                    }

                    is DirectStream -> {
                        addQueryParameter("directStream", "1")
                        addQueryParameter("directStreamAudio", if (profile.copyAudio) "1" else "0")
                        val channels = if (profile.copyAudio) profile.audio.format.channels else 2
                        if (channels != null) addQueryParameter("audioChannelCount", channels.toString())
                        addQueryParameter("X-Plex-Client-Profile-Name", "Generic")
                        val container = if (profile.fragmentedMp4) "mp4" else "mpegts"
                        addQueryParameter(
                            "X-Plex-Client-Profile-Extra",
                            "add-transcode-target(type=videoProfile&context=streaming&protocol=hls" +
                                "&container=$container&videoCodec=h264,hevc&audioCodec=aac,ac3,eac3)",
                        )
                    }
                }
                addQueryParameter("audioStreamID", audio.toString())
                addQueryParameter("subtitleStreamID", subtitle?.toString() ?: "-1")
                addQueryParameter("subtitles", if (subtitle == null) "none" else "burn")
            }.addQueryParameter("videoQuality", "100")
            .addQueryParameter("hasMDE", "1")
            .addQueryParameter("offset", "0")
            .addQueryParameter("X-Plex-Client-Identifier", client)
            .addQueryParameter("X-Plex-Platform", "Chrome")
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
                .singleOrNull()
                ?.rows("Media")
                ?.singleOrNull()
                ?.rows("Part")
                ?.firstOrNull()
                ?.rows("Stream") ?: return false
        val video = streams.singleOrNull { it.text("streamType") == "1" } ?: return false
        val sound = streams.singleOrNull { it.text("streamType") == "2" } ?: return false
        if (sound.text("id") != audio.toString()) return false
        val burns = streams.filter { it.text("streamType") == "3" && it.text("decision") == "burn" }
        if (burns.map { it.text("id") } != listOfNotNull(subtitle?.toString())) return false
        if (profile is DirectStream) {
            if (video.text("decision") != "copy" || video.text("id") != profile.video.id.toString()) return false
            return if (profile.copyAudio) {
                sound.text("decision") == "copy" && sound.text("codec") == profile.audio.format.codec
            } else {
                sound.text("decision") == "transcode" && sound.text("codec") == "aac"
            }
        }
        return video.text("decision") == "transcode" && sound.text("decision") in setOf("copy", "transcode")
    }
}

/** One explicitly requested, seekable conversion. Never expose the server manifest to the TV. */
class CastConversion internal constructor(
    private val calls: Call.Factory,
    request: HlsRequest,
) : Closeable {
    private val endpoint = request.endpoint
    private val session = request.session
    private val lifetime = CoroutineScope(Dispatchers.IO)
    val playlist: String
    val segments: Map<String, HttpUrl>
    val variant: HttpUrl

    init {
        var ready = false
        try {
            if (!request.accepts(calls)) throw ConversionRefused()
            val master = manifest(request.start)
            val size =
                RESOLUTION
                    .find(master.firstOrNull { it.startsWith("#EXT-X-STREAM-INF:") }.orEmpty())
                    ?.groupValues ?: throw ConversionRefused()
            if (!request.profile.accepts(size[1].toInt(), size[2].toInt())) throw ConversionRefused()
            val path = "session/$session/base/index.m3u8"
            if (path !in master) throw ConversionRefused()
            variant = requireNotNull(endpoint.resolve(path))
            val files = mutableMapOf<String, HttpUrl>()
            val mp4 = request.profile.fragmentedMp4
            // Plex calls both kinds of segment .ts. Only the fixed MP4 header and numeric names may cross the relay.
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

                            mp4 && files.isEmpty() && line == "#EXT-X-MAP:URI=\"header\"" -> {
                                files["init.mp4"] = requireNotNull(variant.resolve("header"))
                                appendLine("#EXT-X-MAP:URI=\"init.mp4\"")
                            }

                            SEGMENT.matches(line) -> {
                                if (mp4 && "init.mp4" !in files) throw ConversionRefused()
                                val name = if (mp4) line.removeSuffix(".ts") + ".mp4" else line
                                files[name] = requireNotNull(variant.resolve(line))
                                appendLine(name)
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
            if (files.keys.none { it != "init.mp4" } ||
                !playlist.endsWith("#EXT-X-ENDLIST\n")
            ) {
                throw ConversionRefused()
            }
            segments = files
            // PMS expires a paused conversion after three minutes without a segment request.
            lifetime.launch {
                val ping = Request.Builder().url(requireNotNull(endpoint.resolve("ping?session=$session"))).build()
                while (isActive) {
                    delay(60_000L)
                    try {
                        calls.newCall(ping).execute().close()
                    } catch (_: IOException) {
                        // A missed ping needn't interrupt the buffered video.
                    }
                }
            }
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
        lifetime.cancel()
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
