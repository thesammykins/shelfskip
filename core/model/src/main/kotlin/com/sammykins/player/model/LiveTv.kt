package com.sammykins.player.model

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class LiveChannel<Id>(
    val id: Id,
    val number: String,
    val name: String,
)

data class Programme<Id>(
    val channel: Id,
    val id: String,
    val title: String,
    val start: Instant,
    val end: Instant,
) {
    init {
        require(id.isNotBlank() && title.isNotBlank() && start < end)
    }

    fun airing(at: Instant) = at >= start && at < end
}

enum class RecordingRule { Once, Series }

/** Something a server plans to record. */
interface Booking {
    val rule: RecordingRule
    val title: String

    /** Null for a series rule that names no episode. */
    val start: Instant?

    /** The server lists it but won't record it, usually because no tuner is free. */
    val refused: Boolean

    /** Whether this books [programme] itself. A series rule books its episodes one at a time. */
    fun covers(programme: Programme<*>): Boolean
}

/** Use the viewer's two midnights, even when the clocks change. Include overnight programmes. */
class GuideDay(
    date: LocalDate,
    zone: ZoneId,
) {
    val start: Instant = date.atStartOfDay(zone).toInstant()
    val end: Instant = date.plusDays(1).atStartOfDay(zone).toInstant()

    operator fun contains(programme: Programme<*>) = programme.start < end && programme.end > start
}
