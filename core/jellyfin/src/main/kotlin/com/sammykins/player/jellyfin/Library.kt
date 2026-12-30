package com.sammykins.player.jellyfin

import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.LibraryChoice
import com.sammykins.player.model.LibraryFilter
import com.sammykins.player.model.LibraryQuery
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.LibrarySort
import com.sammykins.player.model.QUEUE_LIMIT
import com.sammykins.player.model.Resolution
import com.sammykins.player.model.SectionKind
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.Track
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

fun Jellyfin.browseSections(): List<LibrarySection> =
    get("UserViews")
        .rows("Items")
        .mapNotNull {
            val kind =
                when (it.text("CollectionType")) {
                    "movies" -> SectionKind.Movies
                    "tvshows" -> SectionKind.Shows
                    null, "mixed", "homevideos" -> SectionKind.Other
                    "boxsets" -> SectionKind.Collections
                    "playlists" -> SectionKind.Playlists
                    else -> return@mapNotNull null
                }
            LibrarySection(it.required("Id"), it.required("Name"), kind)
        }.sortedBy { it.kind == SectionKind.Collections || it.kind == SectionKind.Playlists }

/** What a library shows at a time. */
const val LIBRARY_PAGE = 60

/** The most to read at once when catching up with titles already loaded. */
const val LARGE_PAGE = 480

private val SectionKind.types: String
    get() =
        when (this) {
            SectionKind.Movies -> "Movie,Video"
            SectionKind.Shows -> "Series"
            SectionKind.Other -> "Movie,Series,Video"
            SectionKind.Collections -> "BoxSet"
            SectionKind.Playlists -> "Playlist"
        }

private fun LibrarySort.field(shows: Boolean) =
    when (this) {
        LibrarySort.Title -> "SortName"
        LibrarySort.Added -> "DateCreated,SortName"
        LibrarySort.Released -> "PremiereDate,SortName"
        LibrarySort.Rating -> "CommunityRating,SortName"
        LibrarySort.LastWatched -> if (shows) "SeriesDatePlayed,SortName" else "DatePlayed,SortName"
    }

private val resolutions =
    listOf(
        LibraryChoice(Resolution.UHD.name, "4K"),
        LibraryChoice(Resolution.FULL_HD.name, "1080p"),
        LibraryChoice(Resolution.HD.name, "720p"),
        LibraryChoice(Resolution.SD.name, "SD"),
    )

fun Jellyfin.libraryChoices(
    section: LibrarySection,
    filter: LibraryFilter,
): List<LibraryChoice> {
    // Jellyfin can return genres and years for a folder even when browsing that folder returns 401.
    if (section !in browseSections()) throw JellyfinError(403, false)
    val parent = "parentId" to section.id
    val types = "includeItemTypes" to section.kind.types
    return when (filter) {
        LibraryFilter.Genre -> {
            get("Items/Filters2", parent, types, "recursive" to "true")
                .rows("Genres")
                .map { LibraryChoice(it.required("Id"), it.required("Name")) }
        }

        LibraryFilter.Year -> {
            get("Items/Filters", parent, types)["Years"]
                ?.jsonArray
                .orEmpty()
                .map { it.jsonPrimitive.content }
                .sortedDescending()
                .map { LibraryChoice(it, it) }
        }

        LibraryFilter.Resolution -> {
            resolutions
        }

        LibraryFilter.Collection -> {
            visibleGroups(SectionKind.Collections).map { LibraryChoice(it.id, it.name) }.toList()
        }
    }
}

/** A single viewer's query. Discard the matching IDs together with the pages on refresh or a query change. */
class LibraryListing(
    private val server: Jellyfin,
    private val section: LibrarySection,
    private val query: LibraryQuery = LibraryQuery(),
) {
    private val resolution = query.filters[LibraryFilter.Resolution]?.key
    private val format = query.hdr || resolution != null
    private val members by lazy {
        query.filters[LibraryFilter.Collection]?.let { choice ->
            server.groupRows(choice.key).mapTo(mutableSetOf()) { it.required("Id") }
        }
    }

    // Jellyfin stores streams on episodes, not series. Match both constraints on the same stream.
    private val shows by lazy {
        server
            .items(
                "Items",
                "parentId" to section.id,
                "recursive" to "true",
                "includeItemTypes" to "Episode",
                "fields" to "MediaSources",
                "enableImages" to "false",
                "enableUserData" to "false",
            ).filter { matchesFormat(it) }
            .mapNotNull { it.text("SeriesId") }
            .toSet()
    }

    private fun matchesFormat(row: JsonObject): Boolean =
        row.rows("MediaSources").ifEmpty { listOf(row) }.any { source ->
            source.rows("MediaStreams").any stream@{ stream ->
                if (stream.text("Type") != "Video") return@stream false
                val video = (stream.track() as Track.Video).format
                (resolution == null || video.resolution.name == resolution) &&
                    (!query.hdr || (video.range != null && video.range != DynamicRange.Sdr))
            }
        }

    private fun matches(row: JsonObject): Boolean {
        val id = row.required("Id")
        if (members?.contains(id) == false) return false
        if (!format) return true
        return if (row.text("Type") == "Series") id in shows else matchesFormat(row)
    }

    /** The first titles in the query's order, or some of them at random with [shuffle]. */
    fun queue(shuffle: Boolean): List<Title> {
        var page = page(shuffle = shuffle)
        val titles = page.titles.toMutableList()
        while (titles.size < QUEUE_LIMIT) {
            page = page(page.nextIndex ?: break, shuffle)
            titles += page.titles
        }
        return titles.distinctBy { it.id }.take(QUEUE_LIMIT)
    }

    /**
     * Jellyfin reorders every shuffled request, so later pages can repeat a title. A [limit] above one screen's
     * page is for titles nobody is waiting to see appear.
     */
    fun page(
        start: Int = 0,
        shuffle: Boolean = false,
        limit: Int = LIBRARY_PAGE,
    ): TitlePage {
        require(start >= 0)
        val kind = section.kind
        if (kind == SectionKind.Collections || kind == SectionKind.Playlists) {
            return TitlePage(server.groups(section).toList(), null)
        }
        val fields =
            buildString {
                append("Overview,ProviderIds")
                if (format && kind != SectionKind.Shows) append(",MediaSources")
                if (kind != SectionKind.Movies) append(",RecursiveItemCount")
            }
        val order =
            when {
                !query.descending -> "Ascending"
                !shuffle && query.sort == LibrarySort.Released -> "Descending,Ascending"
                else -> "Descending"
            }
        var offset = start
        do {
            val result =
                server.get(
                    "Items",
                    "parentId" to section.id,
                    "recursive" to "true",
                    "includeItemTypes" to kind.types,
                    "collapseBoxSetItems" to "false",
                    "fields" to fields,
                    "sortBy" to if (shuffle) "Random" else query.sort.field(kind == SectionKind.Shows),
                    "sortOrder" to order,
                    "isPlayed" to if (query.unwatched) "false" else null,
                    "genreIds" to query.filters[LibraryFilter.Genre]?.key,
                    "years" to query.filters[LibraryFilter.Year]?.key,
                    "startIndex" to offset.toString(),
                    "limit" to (if (shuffle) QUEUE_LIMIT else limit).toString(),
                )
            val rows = result.rows("Items")
            val listed = server.groupedTitles(rows.filter(::matches), paged = true)
            // The film was watched in a copy this filter left out.
            val titles = if (query.unwatched) listed.filterNot { it.kind is TitleKind.Movie && it.watched } else listed
            // A local format or membership filter can reject an entire server page.
            offset += rows.size
            if (rows.isEmpty() || offset >= result.required("TotalRecordCount").toInt()) return TitlePage(titles, null)
            if (titles.isNotEmpty()) return TitlePage(titles, offset)
        } while (true)
    }
}
