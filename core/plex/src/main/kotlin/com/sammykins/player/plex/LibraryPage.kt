package com.sammykins.player.plex

import com.sammykins.player.model.Title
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

class LibraryPage internal constructor(
    val titles: List<Title>,
    val nextOffset: Int?,
    internal val records: List<JsonObject> = emptyList(),
    internal val matchingShows: String? = null,
)
