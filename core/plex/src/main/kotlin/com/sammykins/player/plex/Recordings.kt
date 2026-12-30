package com.sammykins.player.plex

import com.sammykins.player.model.Booking
import com.sammykins.player.model.Programme
import com.sammykins.player.model.RecordingRule
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant

/** Plex made the booking, then said another recording has the tuner. */
class PlexTunerBusy : IOException("No tuner is free for this recording")

class PlexBooking internal constructor(
    override val rule: RecordingRule,
    override val title: String,
    override val refused: Boolean,
    internal val storageId: String,
    /** Plex's rule. Deleting it cancels everything it would record. */
    internal val subscription: String,
    /** One episode of a series rule. */
    internal val operation: String?,
    internal val dvr: Int?,
    internal val channel: String?,
    override val start: Instant?,
    private val end: Instant?,
    private val before: Long,
    private val after: Long,
) : Booking {
    internal val from get() = start?.minusSeconds(before)
    internal val until get() = (end ?: start?.plusSeconds(1))?.plusSeconds(after)

    override fun covers(programme: Programme<*>): Boolean {
        val id = programme.channel as? PlexChannelId ?: return false
        return rule == RecordingRule.Once && id.storageId == storageId && id.key == channel &&
            (dvr == null || dvr == id.dvr) && programme.start == start
    }

    internal fun same(other: PlexBooking) =
        storageId == other.storageId && rule == other.rule && subscription == other.subscription &&
            operation == other.operation && channel == other.channel && start == other.start
}

private val RULE_ID = Regex("[0-9]+")
private val OPERATION_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")
private val SHOW_TYPES = setOf("2", "3")
private val TITLE_TYPES = setOf("1", "4")

// Anything else is still to come or recording now.
private val FINISHED = setOf("complete", "cancelled", "postprocessing")

private fun PlexLiveTv.get(
    path: String,
    vararg query: Pair<String, String>,
): JsonObject {
    val url = base.newBuilder().addPathSegments(path)
    query.forEach { (name, value) -> url.addQueryParameter(name, value) }
    return request(Request.Builder().url(url.build()))
}

private fun JsonObject.setting(name: String): String? =
    rows("Setting").firstOrNull { it.text("id") == name }?.let { it.text("value") ?: it.text("default") }

private fun JsonObject.padding(side: String): Long =
    (setting("${side}OffsetMinutes")?.toLongOrNull()?.times(60) ?: setting("${side}OffsetSeconds")?.toLongOrNull() ?: 0)
        .coerceAtLeast(0)

private fun JsonObject.item(vararg names: String): JsonObject? =
    names.firstNotNullOfOrNull { name ->
        when (val value = get(name)) {
            is JsonObject -> value
            is JsonArray -> value.firstOrNull() as? JsonObject
            else -> null
        }
    }

private fun JsonObject.name(): String? =
    listOfNotNull(text("grandparentTitle"), text("title"))
        .filter(String::isNotBlank)
        .distinct()
        .joinToString(" · ")
        .ifEmpty { null }

private fun JsonObject.second(name: String): Instant? =
    text(name)?.toLongOrNull()?.takeIf { it in 1..Instant.MAX.epochSecond }?.let(Instant::ofEpochSecond)

/** The guides this viewer may record from. Plex leaves the feature out for a viewer or server without DVR access. */
private fun PlexLiveTv.recordable(): Set<String> =
    get("media/providers")
        .rows("MediaProvider")
        .filter { provider ->
            provider.rows("Feature").any { it.text("type") == "subscribe" && it.text("flavor") == "record" }
        }.mapNotNull { it.text("identifier") }
        .toSet()

/** Null when this viewer can't record here. */
fun PlexLiveTv.bookings(): List<PlexBooking>? {
    val guides = mappings().mapNotNull { it.epg }.toSet()
    if (guides.isEmpty() || recordable().none { it in guides }) return null
    return schedule()
}

private fun PlexLiveTv.schedule(): List<PlexBooking> {
    val grabs = get("media/subscriptions/scheduled").rows("MediaGrabOperation")
    val now = Instant.now()
    return get("media/subscriptions", "includeGrabs" to "1").rows("MediaSubscription").flatMap { rule ->
        val key = rule.text("key")?.substringAfterLast('/')
        booked(rule, grabs.filter { it.text("mediaSubscriptionID") == key }).filter {
            // A rule can outlast the programme it recorded.
            it.rule == RecordingRule.Series || (it.until ?: now) > now
        }
    }
}

/** A rule and what it will record. Downloads and live viewing use the same Plex API, and neither is a recording. */
private fun PlexLiveTv.booked(
    rule: JsonObject,
    scheduled: List<JsonObject> = emptyList(),
): List<PlexBooking> {
    val key = rule.text("key")?.substringAfterLast('/')?.takeIf(RULE_ID::matches) ?: return emptyList()
    val grabs = (rule.rows("MediaGrabOperation") + scheduled).distinctBy { it.text("id") }
    if (rule.setting("remoteMedia") == "true" || grabs.any { it.flag("rolling") }) return emptyList()
    val series = rule.text("type") in SHOW_TYPES
    if (!series && rule.text("type") !in TITLE_TYPES) return emptyList()
    val name = rule.item("Directory", "Video")?.name() ?: rule.text("title") ?: return emptyList()

    fun booking(
        kind: RecordingRule,
        title: String,
        refused: Boolean = false,
        operation: String? = null,
        dvr: Int? = null,
        channel: String? = null,
        start: Instant? = null,
        end: Instant? = null,
    ) = PlexBooking(
        kind,
        title,
        refused,
        storageId,
        key,
        operation,
        dvr,
        channel,
        start,
        end,
        rule.padding("start"),
        rule.padding("end"),
    )
    val airings =
        grabs.mapNotNull { grab ->
            val status = grab.text("status")
            if (status in FINISHED) return@mapNotNull null
            val item = grab.item("Metadata", "Video") ?: return@mapNotNull null
            val showings = item.rows("Media")
            val media = showings.getOrNull(grab.text("mediaIndex")?.toIntOrNull() ?: 0) ?: return@mapNotNull null
            val id = grab.text("id")?.takeIf(OPERATION_ID::matches)
            if (series && id == null) return@mapNotNull null
            booking(
                RecordingRule.Once,
                item.name() ?: name,
                status == "error",
                id.takeIf { series },
                grab.text("provider")?.substringAfterLast(':')?.toIntOrNull(),
                media.text("channelIdentifier"),
                media.second("beginsAt") ?: return@mapNotNull null,
                media.second("endsAt"),
            )
        }
    if (series) return listOf(booking(RecordingRule.Series, name)) + airings
    if (grabs.isNotEmpty()) return airings
    // Plex schedules about a day ahead. Until then, only the rule's own channel and time say what it will record.
    val channel = mappings().firstOrNull { it.id.key == rule.setting("lineupChannel") }?.id ?: return emptyList()
    val start =
        rule
            .setting("startTimeslot")
            ?.toLongOrNull()
            ?.takeIf { it > 0 }
            ?.let(Instant::ofEpochSecond)
    val show =
        start?.let { at ->
            airings(channel, at, at.plusSeconds(1)).firstOrNull { it.second.start == at }?.second
        }
    return listOf(
        booking(
            RecordingRule.Once,
            name,
            dvr = channel.dvr,
            channel = channel.key,
            start = start ?: return emptyList(),
            end = show?.end,
        ),
    )
}

/** What Plex offers to record for this showing: the showing itself, or its whole show. */
private fun PlexLiveTv.option(
    programme: Programme<PlexChannelId>,
    rule: RecordingRule,
): JsonObject? {
    val showing =
        airings(programme.channel, programme.start, programme.end).firstOrNull { it.second == programme }
            ?: throw IOException("The programme has changed")
    val guid = showing.first.text("guid")?.takeIf(String::isNotBlank) ?: return null
    return get("media/subscriptions/template", "guid" to guid)
        .rows("SubscriptionTemplate")
        .flatMap { it.rows("MediaSubscription") }
        .firstOrNull {
            it.text("type") in (if (rule == RecordingRule.Series) SHOW_TYPES else TITLE_TYPES) &&
                !it.text("parameters").isNullOrBlank()
        }
}

/** An episode whose show Plex can follow and doesn't already. */
fun PlexLiveTv.canRecordSeries(programme: Programme<PlexChannelId>): Boolean {
    val show = option(programme, RecordingRule.Series)?.item("Directory")?.text("guid") ?: return false
    return get("media/subscriptions").rows("MediaSubscription").none {
        it.text("type") in SHOW_TYPES && it.item("Directory")?.text("guid") == show
    }
}

private fun PlexLiveTv.create(
    option: JsonObject,
    programme: Programme<PlexChannelId>,
    rule: RecordingRule,
): String {
    val settings = option.rows("Setting").mapNotNull { row -> row.text("id")?.let { it to option.setting(it) } }.toMap()
    // Without the channel and time, Plex may pick another showing of the same episode.
    val exact =
        if (rule == RecordingRule.Series) {
            emptyMap()
        } else {
            mapOf(
                "oneShot" to "true",
                "lineupChannel" to programme.channel.key,
                "startTimeslot" to programme.start.epochSecond.toString(),
            )
        }
    val url =
        base
            .newBuilder()
            .addPathSegments("media/subscriptions")
            .encodedQuery(option.text("parameters"))
            .addQueryParameter("type", option.text("type"))
            .addQueryParameter("includeGrabs", "1")
    for (target in listOf("targetLibrarySectionID", "targetSectionLocationID")) {
        option.text(target)?.let { url.addQueryParameter(target, it) }
    }
    (settings + exact).forEach { (name, value) -> if (value != null) url.addQueryParameter("prefs[$name]", value) }
    return request(Request.Builder().url(url.build()).post(ByteArray(0).toRequestBody()))
        .rows("MediaSubscription")
        .singleOrNull()
        ?.text("key")
        ?.substringAfterLast('/')
        ?.takeIf(RULE_ID::matches)
        ?: throw IOException("Plex did not confirm the recording")
}

/** Plex can accept a rule and then drop it, so read it back. */
private fun PlexLiveTv.saved(subscription: String): List<PlexBooking> =
    get("media/subscriptions/$subscription", "includeGrabs" to "1")
        .rows("MediaSubscription")
        .flatMap { booked(it) }
        .filter { it.subscription == subscription }

private fun List<PlexBooking>.clashes(
    channel: PlexChannelId,
    from: Instant,
    until: Instant,
    tuners: Int,
): List<PlexBooking> {
    val near =
        filter {
            val start = it.from
            val end = it.until
            !it.refused && it.rule == RecordingRule.Once && (it.dvr == null || it.dvr == channel.dvr) &&
                start != null && end != null && start < until && end > from
        }
    val busiest =
        near.maxOfOrNull { one ->
            val at = maxOf(checkNotNull(one.from), from)
            near.count { checkNotNull(it.from) <= at && checkNotNull(it.until) > at }
        } ?: 0
    return if (busiest >= tuners) near else emptyList()
}

/**
 * Returns the bookings in the way when every tuner is taken. Don't drop one until Plex confirms the viewer's new
 * recording, and take the new one back if Plex won't let this viewer cancel the other.
 */
fun PlexLiveTv.record(
    programme: Programme<PlexChannelId>,
    rule: RecordingRule,
    replace: PlexBooking? = null,
): List<PlexBooking> {
    val guide = mappings(programme.channel).first().epg
    if (guide == null || guide !in recordable()) throw IOException("This viewer cannot record this channel")
    val pending = schedule()
    if (pending.any { it.covers(programme) }) throw IOException("Already scheduled")
    val option = option(programme, rule) ?: throw IOException("Plex can't record this")
    val tuners =
        mappings().filter { it.id.dvr == programme.channel.dvr }.distinctBy { it.device }.sumOf { it.tuners }
    val from = programme.start.minusSeconds(option.padding("start"))
    val clashes = pending.clashes(programme.channel, from, programme.end.plusSeconds(option.padding("end")), tuners)
    if (replace == null && clashes.isNotEmpty()) return clashes
    if (replace != null && clashes.singleOrNull()?.same(replace) != true) throw IOException("The overlap has changed")
    val subscription = create(option, programme, rule)
    val saved = saved(subscription)
    if (rule == RecordingRule.Series) {
        if (saved.none { it.rule == rule }) throw IOException("Plex did not keep the series")
    } else {
        val showing = saved.firstOrNull { it.covers(programme) }
        if (showing == null || (showing.refused && replace == null)) {
            if (saved.isNotEmpty()) delete("media/subscriptions/$subscription")
            throw if (showing == null) IOException("Plex did not keep the recording") else PlexTunerBusy()
        }
    }
    if (replace == null) return emptyList()
    try {
        cancel(replace)
    } catch (e: PlexHttpException) {
        delete("media/subscriptions/$subscription")
        throw e
    }
    // The other booking has gone, so leave this one listed for the viewer to check.
    if (saved(subscription).any { it.covers(programme) && it.refused }) throw IOException("Plex still has no tuner")
    return emptyList()
}

fun PlexLiveTv.cancel(booking: PlexBooking) {
    if (schedule().none { it.same(booking) }) throw IOException("This recording has changed")
    val operation = booking.operation
    delete(
        if (operation == null) {
            "media/subscriptions/${booking.subscription}"
        } else {
            "media/grabbers/operations/$operation"
        },
    )
    if (schedule().any { it.same(booking) }) throw IOException("Cancellation not confirmed")
}
