package com.sammykins.player.plex

import com.sammykins.player.model.LibraryFilter
import com.sammykins.player.model.LibraryQuery
import com.sammykins.player.model.LibrarySort
import com.sammykins.player.model.Title
import com.sammykins.player.model.copyGroups
import com.sammykins.player.model.mergedTitle
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import java.time.LocalDate
import java.time.format.DateTimeParseException

internal val LibraryQuery.order: String
    get() {
        val direction = if (descending) ":desc" else ""
        return when (sort) {
            LibrarySort.Title -> "titleSort$direction"
            LibrarySort.Added -> "addedAt$direction"
            LibrarySort.Released -> "originallyAvailableAt$direction,titleSort:asc"
            LibrarySort.Rating -> "audienceRating$direction"
            LibrarySort.LastWatched -> "lastViewedAt$direction"
        }
    }

internal fun LibraryQuery.applyFormat(
    builder: HttpUrl.Builder,
    shows: Boolean,
) {
    val prefix = if (shows) "episode." else ""
    if (hdr) builder.addQueryParameter("${prefix}hdr", "1")
    filters[LibraryFilter.Resolution]?.let { builder.addQueryParameter("${prefix}resolution", it.key) }
}

// Preserve the precision of the local calendar date: 2026-09 sorts before 2026-09-01 in ascending order.
private fun JsonObject.releaseDate(): String? {
    val date = text("originallyAvailableAt")?.substringBefore(' ')?.substringBefore('T')
    val full =
        when (date?.length) {
            4 -> "$date-01-01"
            7 -> "$date-01"
            10 -> date
            else -> null
        }
    if (full != null) {
        try {
            if (LocalDate.parse(full).year > 0) return date
        } catch (_: DateTimeParseException) {
            // A malformed date doesn't invalidate a separate production year.
        }
    }
    return text("year")
        ?.toIntOrNull()
        ?.takeIf { it in 1..9999 }
        ?.toString()
        ?.padStart(4, '0')
}

/** Retain the title and matching keys across pages, not every Plex response tree. */
internal class LibraryRecord(
    row: JsonObject,
) {
    val type = requireNotNull(row.text("type"))
    val title = row.title()
    val identities = row.identities()
    val sortTitle = row.text("titleSort") ?: title.name
    val added = row.text("addedAt")?.toLongOrNull()
    val released = row.releaseDate()
    val rating = row.text("audienceRating")?.toDoubleOrNull()
}

internal fun List<LibraryRecord>.mergedTitles(index: Map<String, List<String>>): List<Title> =
    copyGroups({ it.title.id }, LibraryRecord::identities, index).map { it.mergedTitle(LibraryRecord::title) }

class LibraryPage internal constructor(
    val titles: List<Title>,
    val nextOffset: Int?,
    /** How far to refresh, including hidden rows and copies merged into one title. */
    val loadedCount: Int = titles.size,
    internal val records: List<LibraryRecord> = emptyList(),
    internal val matchingShows: String? = null,
    internal val copyIndex: Map<String, List<String>> = emptyMap(),
)
