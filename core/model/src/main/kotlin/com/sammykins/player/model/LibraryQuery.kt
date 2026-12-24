package com.sammykins.player.model

enum class LibrarySort { Title, Added, Released, Rating, LastWatched }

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
)

/** A library with the filters a viewer chose, such as its unwatched films. */
data class LibraryView(
    val section: LibrarySection,
    val query: LibraryQuery,
) {
    /** The filters in words. */
    val label =
        buildList {
            if (query.unwatched) add("Unwatched")
            if (query.hdr) add("HDR")
            query.filters.values.mapTo(this) { it.label }
        }.joinToString(" · ")

    /** The same whatever the server calls the library or the filters now. */
    val id =
        with(query) {
            val choices =
                filters.entries.sortedBy { it.key }.joinToString(
                    "",
                ) { (filter, choice) -> "/$filter=${choice.key}" }
            "$PREFIX${section.id}/$sort/$descending/$unwatched/$hdr$choices"
        }

    companion object {
        const val PREFIX = "view:"
    }
}
