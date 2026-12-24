package com.sammykins.player.model

data class SearchResults(
    val titles: List<Title>,
    val nextIndex: Int? = null,
    val groups: List<SearchGroup> = emptyList(),
)

/** A person, genre, collection or playlist whose name answers a search. It opens the titles it holds. */
data class SearchGroup(
    val name: String,
    val kind: Kind,
    /** The server's own identifiers. A person can have one for each job. */
    val ids: List<String>,
    val photo: Artwork? = null,
    val source: CatalogSource? = null,
) {
    enum class Kind { Person, Genre, Collection }

    val key get() = "${source?.storageId}/$kind/$ids"
}

/** As many as anyone reads beside the titles. */
const val SEARCH_GROUPS = 12
