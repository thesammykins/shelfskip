package com.sammykins.player.jellyfin

import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.SubtitleSource
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import java.io.IOException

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
        } ?: throw IOException("Jellyfin cannot play this original")
    return JellyfinPlayback(this, source.part(item, part.originalLanguage), info.required("PlaySessionId"))
}

class JellyfinPlayback internal constructor(
    private val server: Jellyfin,
    val part: MediaPart,
    private val session: String,
) {
    private val item = requireNotNull(part.titleId)
    val url =
        server.url(
            "Videos/$item/stream",
            "static" to "true",
            "mediaSourceId" to part.id,
            "playSessionId" to session,
        )
    val calls get() = server.calls
    val subtitles =
        part.sidecars.map { track ->
            SubtitleSource(track) {
                val path = "Videos/$item/${part.id}/Subtitles/${track.id}/Stream.vtt"
                calls.newCall(Request.Builder().url(server.url(path)).build()).execute().use {
                    if (it.isSuccessful) it.peekBody(SubtitleSource.MAX_BYTES + 1L).bytes() else null
                }
            }
        }

    fun start(positionMs: Long) = report("", positionMs, false)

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
                put("PlayMethod", "DirectPlay")
                put("CanSeek", true)
                put("IsPaused", paused)
                put("PositionTicks", positionMs * TICKS_PER_MS)
            },
        )
    }
}
