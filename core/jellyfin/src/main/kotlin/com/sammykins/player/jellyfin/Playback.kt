package com.sammykins.player.jellyfin

import com.sammykins.player.model.DirectStream
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.StreamLimit
import com.sammykins.player.model.StreamProfile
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

/** Jellyfin's numbers for the tracks in use. A null track isn't known, so the report leaves it out. */
class JellyfinTracks(
    val audio: Long?,
    val subtitle: Long?,
) {
    companion object {
        const val SUBTITLES_OFF = -1L
    }
}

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
    val current = source.part(item, part.originalLanguage, part.is3D).copy(trickplay = part.trickplay)
    return JellyfinPlayback(this, current, info.required("PlaySessionId"))
}

/** PlaybackInfo negotiates only. Opening the returned playlist starts the conversion. */
fun Jellyfin.convert(
    part: MediaPart,
    target: StreamProfile,
    audio: Long,
    subtitle: Long? = null,
): JellyfinPlayback {
    val item = requireNotNull(part.titleId)
    val direct = target as? DirectStream
    val limit = target as? StreamLimit
    require(direct == null || (direct.audio.id == audio && subtitle == null))
    val copied = direct?.takeIf { it.copyAudio }?.audio?.format
    val profile =
        buildJsonObject {
            put("Type", "Video")
            put("Context", "Streaming")
            put("Protocol", "hls")
            put("Container", if (target.fragmentedMp4) "mp4" else "ts")
            put("VideoCodec", direct?.video?.codec ?: "h264")
            put("AudioCodec", copied?.codec ?: "aac")
            put("MaxAudioChannels", (copied?.channels ?: 2).toString())
        }
    val info =
        post(
            "Items/$item/PlaybackInfo",
            buildJsonObject {
                put("MediaSourceId", part.id)
                put("AudioStreamIndex", audio)
                put("SubtitleStreamIndex", subtitle ?: -1L)
                put("EnableDirectPlay", false)
                put("EnableDirectStream", direct != null)
                put("EnableTranscoding", true)
                put("AllowVideoStreamCopy", direct != null)
                if (direct != null) put("AllowAudioStreamCopy", direct.copyAudio)
                if (limit != null) put("MaxStreamingBitrate", limit.kbps * 1000)
                put(
                    "DeviceProfile",
                    buildJsonObject {
                        if (limit != null) put("MaxStreamingBitrate", limit.kbps * 1000)
                        put("TranscodingProfiles", buildJsonArray { add(profile) })
                    },
                )
            },
        )
    val source =
        info.rows("MediaSources").singleOrNull {
            it.text("Id") == part.id && it.text("RequiresOpening") != "true" &&
                (
                    it.text("SupportsTranscoding") == "true" ||
                        (copied != null && it.text("SupportsDirectStream") == "true")
                )
        } ?: throw SourceRefused("Jellyfin cannot convert this file")
    val streams = source.rows("MediaStreams")

    fun hasTrack(
        type: String,
        id: Long,
    ) = streams.any { it.text("Type") == type && it.text("Index") == id.toString() }
    if (!hasTrack("Audio", audio) || (subtitle != null && !hasTrack("Subtitle", subtitle))) {
        throw SourceRefused("Jellyfin cannot supply the selected tracks")
    }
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
                        "videocodec", "audiocodec", "allowaudiostreamcopy" -> if (direct != null) continue

                        "audiobitrate" -> if (copied != null) continue

                        "api_key", "apikey", "token", "maxwidth", "maxheight", "videobitrate", "allowvideostreamcopy",
                        "audiostreamindex", "subtitlestreamindex", "subtitlemethod", "playsessionid", "mediasourceid",
                        "starttimeticks",
                        -> continue
                    }
                    addQueryParameter(key, parameters.queryParameter(key))
                }
                addQueryParameter("MediaSourceId", part.id)
                addQueryParameter("PlaySessionId", session)
                addQueryParameter("AudioStreamIndex", audio.toString())
                addQueryParameter("SubtitleStreamIndex", (subtitle ?: -1L).toString())
                if (subtitle != null) addQueryParameter("SubtitleMethod", "Encode")
                addQueryParameter("AllowVideoStreamCopy", (direct != null).toString())
                if (limit != null) {
                    addQueryParameter("VideoBitRate", (limit.kbps * 1000 - 192000).toString())
                    addQueryParameter("MaxWidth", limit.width.toString())
                    addQueryParameter("MaxHeight", limit.height.toString())
                } else {
                    // PlaybackInfo can insert its default bitrate budget even for a remux.
                    addQueryParameter("VideoCodec", "copy")
                    addQueryParameter("AudioCodec", if (copied != null) "copy" else "aac")
                    addQueryParameter("AllowAudioStreamCopy", (copied != null).toString())
                }
            }.build()
    val tracks = JellyfinTracks(audio, subtitle ?: JellyfinTracks.SUBTITLES_OFF)
    return JellyfinPlayback(this, part, session, stream, direct != null, tracks)
}

/** Sheet [index] of [part]'s [MediaPart.trickplay] pictures, as a JPEG. */
fun Jellyfin.trickplaySheet(
    part: MediaPart,
    index: Int,
): ByteArray {
    val width = requireNotNull(part.trickplay).width
    val sheet = url("Videos/${requireNotNull(part.titleId)}/Trickplay/$width/$index.jpg", "mediaSourceId" to part.id)
    return calls.newCall(Request.Builder().url(sheet).build()).execute().use {
        if (!it.isSuccessful) throw JellyfinError(it.code, false)
        it.body.bytes()
    }
}

fun Jellyfin.subtitles(part: MediaPart): List<SubtitleSource> {
    val item = requireNotNull(part.titleId)
    return part.sidecars.map { track ->
        SubtitleSource(track) {
            val path = "Videos/$item/${part.id}/Subtitles/${track.id}/Stream.${track.format.extension}"
            calls.newCall(Request.Builder().url(url(path)).build()).execute().use {
                if (it.code == 200) it.peekBody(SubtitleSource.MAX_BYTES + 1L).bytes() else null
            }
        }
    }
}

class JellyfinPlayback internal constructor(
    val server: Jellyfin,
    val part: MediaPart,
    private val session: String,
    private val converted: HttpUrl? = null,
    private val directStream: Boolean = false,
    /** The tracks the server put in a conversion. */
    val tracks: JellyfinTracks? = null,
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
        tracks: JellyfinTracks? = null,
    ) = report("", positionMs, paused, tracks)

    fun progress(
        positionMs: Long,
        paused: Boolean,
        tracks: JellyfinTracks? = null,
    ) = report("/Progress", positionMs, paused, tracks)

    fun stop(positionMs: Long) = report("/Stopped", positionMs, false, null)

    private fun report(
        event: String,
        positionMs: Long,
        paused: Boolean,
        tracks: JellyfinTracks?,
    ) {
        server.post(
            "Sessions/Playing$event",
            buildJsonObject {
                put("ItemId", item)
                put("MediaSourceId", part.id)
                put("PlaySessionId", session)
                put(
                    "PlayMethod",
                    when {
                        converted == null -> "DirectPlay"
                        directStream -> "DirectStream"
                        else -> "Transcode"
                    },
                )
                put("CanSeek", true)
                put("IsPaused", paused)
                put("PositionTicks", positionMs * TICKS_PER_MS)
                tracks?.audio?.let { put("AudioStreamIndex", it) }
                tracks?.subtitle?.let { put("SubtitleStreamIndex", it) }
            },
        )
    }
}
