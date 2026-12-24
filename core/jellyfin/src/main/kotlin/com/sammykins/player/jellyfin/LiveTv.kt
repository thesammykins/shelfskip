package com.sammykins.player.jellyfin

import com.sammykins.player.model.GuideDay
import com.sammykins.player.model.LiveChannel
import com.sammykins.player.model.Programme
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.Closeable
import java.time.Instant
import java.time.format.DateTimeParseException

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
fun Jellyfin.tune(
    channel: JellyfinChannelId,
    tuners: Tuners,
): JellyfinLiveStream {
    tuners.finish(this)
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
    val tuner = tuners.session(this, session)
    val opened =
        try {
            tuner.attach()
            openStream(channel, session, source.required("OpenToken"))
        } catch (e: Exception) {
            tuner.abandon()
            throw e
        }
    val live = opened.required("LiveStreamId")
    tuner.register(channel.id, id, session, live)
    if (opened["Id"] != JsonPrimitive(id) || opened["IsInfiniteStream"] != JsonPrimitive(true) ||
        opened["SupportsDirectStream"] != JsonPrimitive(true) || opened["Container"] != JsonPrimitive("ts")
    ) {
        tuner.close()
        throw SourceRefused("Jellyfin did not open the selected live transport stream")
    }
    return JellyfinLiveStream(this, channel.id, id, session, live, tuner)
}

private fun Jellyfin.openStream(
    channel: JellyfinChannelId,
    session: String,
    token: String,
): JsonObject {
    val opened =
        openLiveStream(
            buildJsonObject {
                put("ItemId", channel.id)
                put("PlaySessionId", session)
                put("OpenToken", token)
                put("EnableDirectPlay", false)
                put("EnableDirectStream", true)
            },
        )["MediaSource"] as? JsonObject ?: throw SourceRefused("Jellyfin could not open the tuner")
    if (opened.text("LiveStreamId").isNullOrBlank()) throw SourceRefused("Missing live stream ID")
    return opened
}

/** Close after releasing the reader, including when playback never starts. */
class JellyfinLiveStream internal constructor(
    private val server: Jellyfin,
    item: String,
    source: String,
    session: String,
    live: String,
    private val tuner: TunerSession,
) : Closeable {
    val calls get() = server.calls
    val lost get() = tuner.lost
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
        tuner.close()
    }
}
