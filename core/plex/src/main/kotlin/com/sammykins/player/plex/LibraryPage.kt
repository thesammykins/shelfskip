package com.sammykins.player.plex

import com.sammykins.player.model.Title
import com.sammykins.player.model.copyGroups
import com.sammykins.player.model.mergedTitle
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl

enum class LibrarySort(
    internal val field: String,
) {
    Title("titleSort"),
    Added("addedAt"),
    Released("originallyAvailableAt"),
    Rating("audienceRating"),
    LastWatched("lastViewedAt"),
}

enum class LibraryFilter { Genre, Year, Resolution, Collection }

data class LibraryChoice(
    val key: String,
    val label: String,
)

data class LibraryQuery(
    val sort: LibrarySort = LibrarySort.Title,
    val descending: Boolean = sort != LibrarySort.Title,
    val unwatched: Boolean = false,
    val hdr: Boolean = false,
    val filters: Map<LibraryFilter, LibraryChoice> = emptyMap(),
) {
    internal fun applyFormat(
        builder: HttpUrl.Builder,
        shows: Boolean,
    ) {
        val prefix = if (shows) "episode." else ""
        if (hdr) builder.addQueryParameter("${prefix}hdr", "1")
        filters[LibraryFilter.Resolution]?.let { builder.addQueryParameter("${prefix}resolution", it.key) }
    }
}

/** Retain the title and matching keys across pages, not every Plex response tree. */
internal class LibraryRecord(
    row: JsonObject,
) {
    val type = requireNotNull(row.text("type"))
    val title = row.title()
    val identities = row.identities()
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
