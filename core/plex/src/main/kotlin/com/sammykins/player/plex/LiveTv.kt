package com.sammykins.player.plex

import com.sammykins.player.model.GuideDay
import com.sammykins.player.model.LiveChannel
import com.sammykins.player.model.Programme
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.Closeable
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset.UTC
import java.util.UUID

private val CHANNEL = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,255}")

data class PlexChannelId(
    val storageId: String,
    val dvr: Int,
    val key: String,
) {
    init {
        require(dvr > 0 && key.matches(CHANNEL))
    }
}

/** Only the selected PMS's enabled tuner mappings can authorise a tune. Never use a cloud channel feed. */
class PlexLiveTv internal constructor(
    internal val base: HttpUrl,
    internal val storageId: String,
    private val http: Call.Factory,
) {
    internal class Mapping(
        val id: PlexChannelId,
        val device: String,
        val number: String,
        val epg: String?,
        val tuners: Int,
    )

    internal fun mappings(): List<Mapping> =
        buildList {
            val dvrs = request(Request.Builder().url(base.newBuilder().addPathSegments("livetv/dvrs").build()))
            for (row in dvrs.rows("Dvr")) {
                val dvr = row.text("key")?.toIntOrNull()?.takeIf { it > 0 } ?: continue
                val epg =
                    row.text("epgIdentifier")?.takeIf {
                        it.matches(Regex("tv\\.plex\\.providers\\.epg\\.(xmltv|cloud|custom):$dvr"))
                    }
                for (device in row.rows("Device")) {
                    if (device.text("protocol") != "livetv" || device.text("state") != "enabled") continue
                    val deviceId = device.text("key")?.takeIf(String::isNotBlank) ?: continue
                    val tuners = device.text("tuners")?.toIntOrNull()?.takeIf { it > 0 } ?: 1
                    for (mapping in device.rows("ChannelMapping")) {
                        if (mapping.text("enabled") != "1") continue
                        val key = mapping.text("channelKey")?.takeIf(CHANNEL::matches) ?: continue
                        val number = mapping.text("deviceIdentifier")?.takeIf(String::isNotBlank) ?: continue
                        add(Mapping(PlexChannelId(storageId, dvr, key), deviceId, number, epg, tuners))
                    }
                }
            }
        }

    internal fun mappings(channel: PlexChannelId): List<Mapping> {
        if (channel.storageId != storageId) throw IOException("This channel belongs to another login")
        return mappings().filter { it.id == channel }.ifEmpty { throw IOException("No tuner for this channel") }
    }

    private fun lineup(epg: String) =
        request(Request.Builder().url(base.newBuilder().addPathSegments("$epg/lineups/dvr/channels").build()))
            .rows("Channel")
            .associateBy { it.text("id") }

    fun channels(): List<LiveChannel<PlexChannelId>> =
        mappings().distinctBy { it.id }.groupBy { it.epg }.flatMap { (epg, mappings) ->
            val rows = epg?.let(::lineup).orEmpty()
            mappings.map { mapping ->
                val name = rows[mapping.id.key]?.text("title")?.takeIf(String::isNotBlank) ?: mapping.number
                LiveChannel(mapping.id, mapping.number, name)
            }
        }

    fun programmes(
        channel: PlexChannelId,
        day: GuideDay,
    ): List<Programme<PlexChannelId>> =
        airings(channel, day.start, day.end)
            .map { it.second }
            .filter { it in day }
            .distinctBy { it.id }
            .sortedBy { it.start }

    /** Each showing on the UTC dates the times touch, with the listing it came from. */
    internal fun airings(
        channel: PlexChannelId,
        from: Instant,
        until: Instant,
    ): List<Pair<JsonObject, Programme<PlexChannelId>>> {
        val epg = mappings(channel).first().epg ?: return emptyList()
        val gridKey = lineup(epg)[channel.key]?.text("gridKey") ?: return emptyList()
        val url = base.newBuilder().addPathSegments("$epg/grid").addQueryParameter("channelGridKey", gridKey)
        val airings = mutableListOf<Pair<JsonObject, Programme<PlexChannelId>>>()
        var date = from.atZone(UTC).toLocalDate()
        while (date.atStartOfDay(UTC).toInstant() < until) {
            val grid = request(Request.Builder().url(url.setQueryParameter("date", date.toString()).build()))
            for (item in grid.rows("Metadata")) {
                val title = item.text("title")?.takeIf(String::isNotBlank) ?: continue
                for (media in item.rows("Media")) {
                    if (media.text("protocol") != "livetv" || media.text("channelIdentifier") != channel.key) continue
                    val id = media.text("id")?.takeIf(String::isNotBlank) ?: continue
                    val start = media.text("beginsAt")?.toLongOrNull() ?: continue
                    val end = media.text("endsAt")?.toLongOrNull() ?: continue
                    if (start >= end || start !in 0..MAX_EPOCH || end > MAX_EPOCH) continue
                    airings +=
                        item to Programme(channel, id, title, Instant.ofEpochSecond(start), Instant.ofEpochSecond(end))
                }
            }
            date = date.plusDays(1)
        }
        return airings
    }

    fun tune(channel: PlexChannelId): PlexLiveStream {
        val devices = mappings(channel)
        val consumer = UUID.randomUUID().toString()
        val endpoint =
            base
                .newBuilder()
                .addPathSegments(
                    "livetv/dvrs/${channel.dvr}/channels/${channel.key}/tune",
                ).build()
        val result =
            request(
                Request
                    .Builder()
                    .url(endpoint)
                    .header("X-Plex-Session-Identifier", consumer)
                    .post(ByteArray(0).toRequestBody()),
            )
        val subscription = result.rows("MediaSubscription").singleOrNull()
        val operation = subscription?.rows("MediaGrabOperation")?.singleOrNull()
        val id = "${channel.key}-$consumer"
        // A tuner can be shared. Never cancel a recording or someone else's rolling grab.
        if (operation?.text("id") != id || operation.text("rolling") != "true") {
            throw IOException("Plex did not start this live session")
        }
        val stop = base.newBuilder().addPathSegments("media/grabbers/operations/$id").build()
        var ready = false
        try {
            val item = operation["Metadata"] as? JsonObject
            val media = item?.rows("Media")?.singleOrNull()
            val session = media?.text("uuid")
            if (session == null || !SESSION.matches(session) || media.text("origin") != "livetv" ||
                media.text("protocol") != "hls" || media.text("channelIdentifier") != channel.key ||
                devices.none { it.device == operation.text("deviceID") }
            ) {
                throw IOException("Plex did not return the selected tuner stream")
            }
            val path = "livetv/sessions/$session/$consumer/index.m3u8"
            val timeline =
                base
                    .newBuilder()
                    .addPathSegments(":/timeline")
                    .addQueryParameter("key", "/livetv/sessions/$session")
                    .addQueryParameter("ratingKey", item.text("ratingKey"))
                    .addQueryParameter("duration", item.text("duration"))
                    .build()
            val stream = PlexLiveStream(http, base.newBuilder().addPathSegments(path).build(), stop, timeline, consumer)
            ready = true
            return stream
        } finally {
            if (!ready) http.delete(stop)
        }
    }

    internal fun request(builder: Request.Builder): JsonObject = http.newCall(builder.build()).container()

    internal fun delete(path: String) = http.delete(base.newBuilder().addPathSegments(path).build())
}

private val MAX_EPOCH = Instant.MAX.epochSecond
private val SESSION = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
private val SEGMENT = Regex("[0-9]+\\.ts")

/** Something already gone counts as deleted. */
private fun Call.Factory.delete(url: HttpUrl) {
    newCall(
        Request
            .Builder()
            .url(url)
            .delete()
            .build(),
    ).execute().use {
        if (!it.isSuccessful && it.code != 404) throw PlexHttpException(it.code)
    }
}

class PlexLiveStream internal constructor(
    private val http: Call.Factory,
    val url: HttpUrl,
    private val stop: HttpUrl,
    private val timeline: HttpUrl,
    private val consumer: String,
) : Closeable {
    val calls =
        Call.Factory { request ->
            val file = request.url.pathSegments.last()
            if (request.method != "GET" ||
                (request.url != url && (!SEGMENT.matches(file) || request.url != url.resolve(file)))
            ) {
                throw IOException("Not a segment of this live session")
            }
            http.newCall(request)
        }
    private var closed = false

    /** Report changes and every ten seconds, including while paused. Live sessions aren't library bookmarks. */
    @Synchronized
    fun report(
        state: PlayState,
        positionMs: Long,
    ) {
        if (closed) return
        val target =
            timeline
                .newBuilder()
                .addQueryParameter("state", state.name.lowercase())
                .addQueryParameter("time", positionMs.coerceAtLeast(0).toString())
                .build()
        val request =
            Request
                .Builder()
                .url(target)
                .header("X-Plex-Session-Identifier", consumer)
                .post(ByteArray(0).toRequestBody())
                .build()
        http.newCall(request).execute().use {
            if (!it.isSuccessful) throw PlexHttpException(it.code)
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        http.delete(stop)
    }
}
