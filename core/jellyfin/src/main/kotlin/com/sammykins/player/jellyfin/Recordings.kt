package com.sammykins.player.jellyfin

import com.sammykins.player.model.Booking
import com.sammykins.player.model.Programme
import com.sammykins.player.model.RecordingRule
import kotlinx.serialization.json.JsonObject

private val RecordingRule.path get() =
    when (this) {
        RecordingRule.Once -> "LiveTv/Timers"
        RecordingRule.Series -> "LiveTv/SeriesTimers"
    }

class JellyfinTimer internal constructor(
    internal val id: String,
    override val rule: RecordingRule,
    val programme: Programme<JellyfinChannelId>,
    private val prePadding: Long,
    private val postPadding: Long,
) : Booking {
    override val title get() = programme.title
    override val start get() = programme.start
    override val refused get() = false

    /** A series rule keeps the programme it was made from, even after that episode is cancelled. */
    override fun covers(programme: Programme<*>) = rule == RecordingRule.Once && this.programme == programme

    /** A possible clash, not proof of one. The viewer cannot see the server's tuner capacity. */
    fun overlaps(other: Programme<JellyfinChannelId>): Boolean =
        rule == RecordingRule.Once && programme.channel.storageId == other.channel.storageId &&
            programme.start.minusSeconds(prePadding) < other.end && programme.end.plusSeconds(postPadding) > other.start
}

class JellyfinRecording internal constructor(
    internal val storageId: String,
    val id: String,
    val title: String,
)

// Jellyfin keeps a cancelled episode of a series in the list so the rule doesn't schedule it again.
private val PENDING = setOf("New", "InProgress", "ConflictedOk", "ConflictedNotOk")

private fun JsonObject.requireManagement() {
    if (text("EnableLiveTvManagement") != "true") throw SourceRefused("This viewer cannot manage recordings")
}

fun Jellyfin.canManageRecordings() = livePolicy().text("EnableLiveTvManagement") == "true"

/** A series episode with no rule yet. Jellyfin links every episode a rule covers, cancelled ones included. */
fun Jellyfin.canRecordSeries(programme: Programme<JellyfinChannelId>): Boolean {
    if (programme.channel.storageId != storageId || !programme.id.matches(LIVE_ID)) return false
    val item = get("LiveTv/Programs/${programme.id}")
    return item.text("Id") == programme.id && item.text("ServerId") == serverId &&
        item.text("ChannelId") == programme.channel.id && item.text("IsSeries") == "true" &&
        item.text("SeriesTimerId") == null
}

fun Jellyfin.schedule(
    programme: Programme<JellyfinChannelId>,
    rule: RecordingRule,
) {
    checkLiveChannel(programme.channel).requireManagement()
    require(programme.id.matches(LIVE_ID))
    val defaults = get("LiveTv/Timers/Defaults", "programId" to programme.id)
    if (defaults.text("ServerId") != serverId || defaults.text("ProgramId") != programme.id ||
        defaults.text("ChannelId") != programme.channel.id || defaults.text("Name") != programme.title ||
        defaults.instant("StartDate") != programme.start || defaults.instant("EndDate") != programme.end
    ) {
        throw SourceRefused("The programme has changed")
    }
    if (rule == RecordingRule.Series && !canRecordSeries(programme)) {
        throw SourceRefused("Jellyfin can't record this series")
    }
    post(rule.path, defaults)
}

/** Don't drop an existing booking until the server confirms the viewer's new one. */
fun Jellyfin.record(
    programme: Programme<JellyfinChannelId>,
    rule: RecordingRule,
    replace: JellyfinTimer? = null,
): List<JellyfinTimer> {
    val pending = timers(RecordingRule.Once)
    if (pending.any { it.programme == programme }) throw SourceRefused("Already scheduled")
    val conflicts = pending.filter { it.overlaps(programme) }
    if (replace == null && conflicts.isNotEmpty()) return conflicts
    val other = conflicts.singleOrNull()
    if (replace != null &&
        (other?.id != replace.id || other.programme != replace.programme || replace.rule != RecordingRule.Once)
    ) {
        throw SourceRefused("The overlap has changed")
    }
    schedule(programme, rule)
    if (timers(rule).none { it.programme == programme }) throw SourceRefused("Recording not confirmed")
    if (replace != null) cancel(replace)
    return emptyList()
}

fun Jellyfin.timers(rule: RecordingRule): List<JellyfinTimer> {
    livePolicy().requireManagement()
    return get(rule.path)
        .rows("Items")
        .mapNotNull { row ->
            if (row.text("ServerId") != serverId) return@mapNotNull null
            if (rule == RecordingRule.Once && row.text("Status") !in PENDING) return@mapNotNull null
            val id = row.text("Id")?.takeIf(LIVE_ID::matches) ?: return@mapNotNull null
            val channel = row.text("ChannelId")?.takeIf(LIVE_ID::matches) ?: return@mapNotNull null
            val show = row.text("ProgramId")?.takeIf(LIVE_ID::matches) ?: return@mapNotNull null
            val name = row.text("Name")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val start = row.instant("StartDate") ?: return@mapNotNull null
            val end = row.instant("EndDate")?.takeIf { it > start } ?: return@mapNotNull null
            JellyfinTimer(
                id,
                rule,
                Programme(JellyfinChannelId(storageId, channel), show, name, start, end),
                row.text("PrePaddingSeconds")?.toIntOrNull()?.toLong() ?: 0,
                row.text("PostPaddingSeconds")?.toIntOrNull()?.toLong() ?: 0,
            )
        }.sortedBy { it.programme.start }
}

fun Jellyfin.cancel(timer: JellyfinTimer) {
    if (timer.programme.channel.storageId != storageId ||
        timers(timer.rule).none { it.id == timer.id && it.programme == timer.programme }
    ) {
        throw SourceRefused("This recording schedule has changed")
    }
    send("DELETE", "${timer.rule.path}/${timer.id}")
    if (timers(timer.rule).any { it.id == timer.id }) throw SourceRefused("Cancellation not confirmed")
}

fun Jellyfin.recordings(): List<JellyfinRecording> {
    livePolicy().requireManagement()
    return get("LiveTv/Recordings", "isInProgress" to "false").rows("Items").mapNotNull { item ->
        if (item.text("ServerId") != serverId || item.text("IsFolder") != "false") return@mapNotNull null
        val id = item.text("Id")?.takeIf(LIVE_ID::matches) ?: return@mapNotNull null
        val name = item.text("Name")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        JellyfinRecording(storageId, id, name)
    }
}

fun Jellyfin.deleteRecording(recording: JellyfinRecording) {
    if (recording.storageId != storageId ||
        recordings().none { it.id == recording.id && it.title == recording.title }
    ) {
        throw SourceRefused("This recording has changed")
    }
    if (!canDeleteRecording(recording)) throw SourceRefused("This viewer cannot delete the recording")
    // DELETE LiveTv/Recordings removes only the catalogue entry. Items also checks the viewer's file permission.
    send("DELETE", "Items/${recording.id}")
    if (recordings().any { it.id == recording.id }) throw SourceRefused("Deletion not confirmed")
}

fun Jellyfin.canDeleteRecording(recording: JellyfinRecording): Boolean {
    if (recording.storageId != storageId) return false
    val item = get("Items/${recording.id}")
    if (item.text("ServerId") != serverId || item.text("Id") != recording.id || item.text("Name") != recording.title ||
        item.text("IsFolder") != "false" || item.text("CanDelete") != "true" ||
        (item.text("PartCount") ?: "1") != "1" || item.rows("MediaSources").size != 1
    ) {
        return false
    }
    return true
}
