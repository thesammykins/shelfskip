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
