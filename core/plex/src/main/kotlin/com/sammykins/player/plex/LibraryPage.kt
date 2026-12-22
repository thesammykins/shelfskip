package com.sammykins.player.plex

import com.sammykins.player.model.LibraryFilter
import com.sammykins.player.model.LibraryQuery
import com.sammykins.player.model.LibrarySort
import com.sammykins.player.model.Title
import com.sammykins.player.model.copyGroups
import com.sammykins.player.model.mergedTitle
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl

internal val LibrarySort.field: String
    get() =
        when (this) {
            LibrarySort.Title -> "titleSort"
            LibrarySort.Added -> "addedAt"
            LibrarySort.Released -> "originallyAvailableAt"
            LibrarySort.Rating -> "audienceRating"
            LibrarySort.LastWatched -> "lastViewedAt"
        }

internal fun LibraryQuery.applyFormat(
    builder: HttpUrl.Builder,
    shows: Boolean,
) {
    val prefix = if (shows) "episode." else ""
    if (hdr) builder.addQueryParameter("${prefix}hdr", "1")
    filters[LibraryFilter.Resolution]?.let { builder.addQueryParameter("${prefix}resolution", it.key) }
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
    val released = row.text("originallyAvailableAt")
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
