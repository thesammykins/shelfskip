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

/** Use the viewer's two midnights, even when the clocks change. Include overnight programmes. */
class GuideDay(
    date: LocalDate,
    zone: ZoneId,
) {
    val start: Instant = date.atStartOfDay(zone).toInstant()
    val end: Instant = date.plusDays(1).atStartOfDay(zone).toInstant()

    operator fun contains(programme: Programme<*>) = programme.start < end && programme.end > start
}
