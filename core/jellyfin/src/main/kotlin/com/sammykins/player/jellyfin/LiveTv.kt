package com.sammykins.player.jellyfin

import com.sammykins.player.model.GuideDay
import com.sammykins.player.model.LiveChannel
import com.sammykins.player.model.Programme
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable
import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeParseException
import kotlin.concurrent.thread

internal val LIVE_ID = Regex("[0-9a-fA-F]{32}")

data class JellyfinChannelId(
    val storageId: String,
    val id: String,
) {
    init {
        require(id.matches(LIVE_ID))
    }
}

private fun Jellyfin.channel(item: JsonObject): LiveChannel<JellyfinChannelId>? {
    if (item.text("ServerId") != serverId || item.text("Type") != "TvChannel" ||
        item.text("ChannelType") != "TV"
    ) {
        return null
    }
    val id = item.text("Id")?.takeIf(LIVE_ID::matches) ?: return null
    val name = item.text("Name")?.takeIf(String::isNotBlank) ?: return null
    return LiveChannel(JellyfinChannelId(storageId, id), item.text("Number").orEmpty(), name)
}

fun Jellyfin.liveChannels(): List<LiveChannel<JellyfinChannelId>> {
    try {
        livePolicy()
    } catch (_: SourceRefused) {
        return emptyList()
    }
    return get("LiveTv/Channels").rows("Items").mapNotNull { channel(it) }.distinctBy { it.id }
}

internal fun Jellyfin.checkLiveChannel(channel: JellyfinChannelId): JsonObject {
    if (channel.storageId != storageId) throw SourceRefused("This channel belongs to another login")
    val policy = livePolicy()
    if (channel(get("LiveTv/Channels/${channel.id}"))?.id != channel) {
        throw SourceRefused("Jellyfin did not return the selected TV channel")
    }
    return policy
}

internal fun JsonObject.instant(field: String): Instant? =
    try {
        text(field)?.let(Instant::parse)
    } catch (_: DateTimeParseException) {
        null
    }

fun Jellyfin.programmes(
    channel: JellyfinChannelId,
    day: GuideDay,
): List<Programme<JellyfinChannelId>> {
    checkLiveChannel(channel)
    return get(
        "LiveTv/Programs",
        "channelIds" to channel.id,
        "minEndDate" to day.start.toString(),
        "maxStartDate" to day.end.toString(),
    ).rows("Items")
        .mapNotNull { item ->
            if (item.text("ServerId") != serverId || item.text("ChannelId") != channel.id ||
                item.text("Type") != "Program"
            ) {
                return@mapNotNull null
            }
            val id = item.text("Id")?.takeIf(LIVE_ID::matches) ?: return@mapNotNull null
            val name = item.text("Name")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val start = item.instant("StartDate") ?: return@mapNotNull null
            val end = item.instant("EndDate")?.takeIf { it > start } ?: return@mapNotNull null
            Programme(channel, id, name, start, end).takeIf { it in day }
        }.distinctBy { it.id }
        .sortedBy { it.start }
}

/** Open the server's tuner, never the upstream playlist or the URL in MediaSource.Path. */
fun Jellyfin.tune(channel: JellyfinChannelId): JellyfinLiveStream {
    tunerReleases.flush()
    checkLiveChannel(channel)
    val info =
        post(
            "Items/${channel.id}/PlaybackInfo",
            buildJsonObject {
                put("AutoOpenLiveStream", false)
                put("EnableDirectPlay", false)
                put("EnableDirectStream", true)
                put("EnableTranscoding", false)
            },
        )
    val source =
        info.rows("MediaSources").firstOrNull {
            it.text("IsInfiniteStream") == "true" && it.text("RequiresOpening") == "true" &&
                it.text("SupportsDirectStream") == "true" && !it.text("OpenToken").isNullOrBlank()
        } ?: throw SourceRefused("Jellyfin has no direct live stream")
    val session = info.required("PlaySessionId")
    val id = source.required("Id")
    val opened =
        post(
            "LiveStreams/Open",
            buildJsonObject {
                put("ItemId", channel.id)
                put("PlaySessionId", session)
                put("OpenToken", source.required("OpenToken"))
                put("EnableDirectPlay", false)
                put("EnableDirectStream", true)
            },
        )["MediaSource"] as? JsonObject ?: throw SourceRefused("Jellyfin could not open the tuner")
    val live = opened.text("LiveStreamId")?.takeIf(String::isNotBlank) ?: throw SourceRefused("Missing live stream ID")
    if (opened["Id"] != JsonPrimitive(id) || opened["IsInfiniteStream"] != JsonPrimitive(true) ||
        opened["SupportsDirectStream"] != JsonPrimitive(true) || opened["Container"] != JsonPrimitive("ts")
    ) {
        closeLiveStream(live)
        throw SourceRefused("Jellyfin did not open the selected live transport stream")
    }
    return JellyfinLiveStream(this, channel.id, id, session, live)
}

private fun Jellyfin.closeLiveStream(id: String) = tunerReleases.release(id)

/**
 * Releases that never left this device, such as one made while offline. An unsent release holds the tuner until
 * the server restarts, so send it before the next tune, and keep trying in case there isn't one.
 *
 * Jellyfin shares a stream between viewers and counts them, so a second release takes someone else's place.
 * Drop one that may have arrived, even though that can leave the tuner open.
 */
internal class TunerReleases(
    private val send: (String) -> Unit,
) {
    private val unsent = ArrayDeque<String>()
    private var retrying = false

    @Synchronized
    fun release(id: String) {
        unsent += id
        flush()
    }

    @Synchronized
    fun flush() {
        while (unsent.isNotEmpty()) {
            try {
                send(unsent.first())
            } catch (_: NotSent) {
                return retryLater()
            } catch (_: IOException) {
                // It may have arrived, or the server refused it.
            }
            unsent.removeFirst()
        }
    }

    private fun retryLater() {
        if (retrying) return
        retrying = true
        thread(isDaemon = true, name = "Release tuner") {
            var wait = 5_000L
            do {
                Thread.sleep(wait)
                wait = (wait * 2).coerceAtMost(60_000)
            } while (!sent())
        }
    }

    @Synchronized
    private fun sent(): Boolean {
        flush()
        if (unsent.isEmpty()) retrying = false
        return unsent.isEmpty()
    }
}

/** Close after releasing the reader, including when playback never starts. */
class JellyfinLiveStream internal constructor(
    private val server: Jellyfin,
    item: String,
    source: String,
    session: String,
    private val live: String,
) : Closeable {
    val calls get() = server.calls
    val url =
        server.url(
            "Videos/$item/stream",
            "static" to "true",
            "mediaSourceId" to source,
            "playSessionId" to session,
            "liveStreamId" to live,
        )
    private var closed = false

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        server.closeLiveStream(live)
    }
}
