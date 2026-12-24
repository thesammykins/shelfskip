package com.sammykins.player.plex

import com.sammykins.player.model.LibraryChoice
import com.sammykins.player.model.LibraryFilter
import com.sammykins.player.model.LibraryQuery
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.LibrarySort
import com.sammykins.player.model.QUEUE_LIMIT
import com.sammykins.player.model.SectionKind
import com.sammykins.player.model.Title
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.merge

/** A cursor and copy index belong to exactly one server, even for an All Movies query. */
class ShelfPage internal constructor(
    internal val pages: Map<PlexSource, LibraryPage>,
    internal val query: LibraryQuery,
) {
    val loadedCount = pages.values.sumOf { it.loadedCount }
    val nextOffset = loadedCount.takeIf { pages.values.any { it.nextOffset != null } }
    val titles: List<Title> = merged()

    private fun merged(): List<Title> {
        if (pages.size == 1) {
            val (source, page) = pages.entries.single()
            return if (source.name == null) page.titles else page.titles.map(source::card)
        }
        val records =
            pages
                .flatMap { (source, page) ->
                    page.records.map { "${source.server.storageId}:${it.title.id}" to it }
                }.toMap()
        val order =
            when (query.sort) {
                LibrarySort.Title -> {
                    compareBy<Title, String>(String.CASE_INSENSITIVE_ORDER) {
                        records[it.cardId]?.sortTitle
                            ?: it.name
                    }
                }

                LibrarySort.Added -> {
                    compareBy { title: Title -> records[title.cardId]?.added }
                }

                LibrarySort.Released -> {
                    compareBy { title: Title -> records[title.cardId]?.released }
                }

                LibrarySort.Rating -> {
                    compareBy { title: Title -> records[title.cardId]?.rating }
                }

                LibrarySort.LastWatched -> {
                    compareBy(Title::lastViewedAtMs)
                }
            }.let { if (query.descending) it.reversed() else it }
        // Don't expose the tail of one page ahead of unseen rows on another server.
        val boundary =
            pages
                .mapNotNull { (source, page) ->
                    if (page.nextOffset == null) null else page.titles.lastOrNull()?.let(source::card)
                }.minWithOrNull(order)
        return pages
            .flatMap { (source, page) -> page.titles.map(source::card) }
            .filter { boundary == null || order.compare(it, boundary) <= 0 }
            .sortedWith(order)
    }
}

/** The last section of each kind is that machine's combined view. Keep its pinned libraries separate. */
class ShelfLibrary(
    private val shelf: PlexShelf,
) {
    private val sources = shelf.sources
    private val combined = sources.size > 1
    private var sections = emptyMap<String, Map<PlexSource, LibrarySection>>()
    val libraryRevision get() = sources.map { it.server.libraryRevision }
    val viewingProgressChanges = sources.map { it.server.viewingProgressChanges }.merge()

    private suspend fun <T : Any> read(
        selected: Collection<PlexSource> = sources,
        load: suspend (PlexSource) -> T,
    ): Map<PlexSource, T> = selected.readEach(combined, load)

    suspend fun sections() {
        read { it.server.sections() }
    }

    suspend fun browseSections(): List<LibrarySection> {
        val listings = read { it.server.browseSections() }
        val result = linkedMapOf<LibrarySection, MutableMap<PlexSource, LibrarySection>>()
        for ((source, list) in listings) {
            val main = list.associateBy { it.kind }
            for (section in list) {
                val visible =
                    when {
                        !combined -> {
                            section
                        }

                        main[section.kind] != section -> {
                            section.copy(
                                id = "${source.server.storageId}:${section.id}",
                                name = "${section.name} · ${source.name}",
                            )
                        }

                        else -> {
                            LibrarySection(
                                "all:${section.kind}",
                                when (section.kind) {
                                    SectionKind.Shows -> "TV Shows"
                                    SectionKind.Movies -> "Movies"
                                    else -> section.name
                                },
                                section.kind,
                            )
                        }
                    }
                result.getOrPut(visible) { mutableMapOf() }[source] = section
            }
        }
        sections = result.mapKeys { it.key.id }
        return result.keys.toList()
    }

    suspend fun scanLibrary(section: LibrarySection) {
        val targets = sections.getValue(section.id)
        coroutineScope {
            targets
                .map { (source, local) ->
                    async {
                        if (!source.active()) throw PlexSignInRequired()
                        source.server.scanLibrary(local)
                    }
                }.awaitAll()
        }
    }

    suspend fun libraryChoices(
        section: LibrarySection,
        filter: LibraryFilter,
    ): List<LibraryChoice> {
        val targets = sections.getValue(section.id)
        val choices = read(targets.keys) { it.server.libraryChoices(targets.getValue(it), filter) }.values.flatten()
        return if (combined) choices.distinctBy { it.label }.map { LibraryChoice(it.label, it.label) } else choices
    }

    suspend fun libraryPage(
        section: LibrarySection,
        previous: ShelfPage?,
        query: LibraryQuery,
    ) = ShelfPage(pages(section, previous, query), query)

    /** The first titles that match [query], in its order, or some of them at random with [shuffle]. */
    suspend fun queue(
        section: LibrarySection,
        query: LibraryQuery,
        shuffle: Boolean,
    ): List<Title> {
        if (shuffle) {
            return pages(section, null, query, shuffle = true)
                .flatMap { (source, page) -> if (source.name == null) page.titles else page.titles.map(source::card) }
                .shuffled()
                .take(QUEUE_LIMIT)
        }
        var page = libraryPage(section, null, query)
        while (page.nextOffset != null && page.titles.size < QUEUE_LIMIT) page = libraryPage(section, page, query)
        return page.titles.take(QUEUE_LIMIT)
    }

    private suspend fun pages(
        section: LibrarySection,
        previous: ShelfPage?,
        query: LibraryQuery,
        shuffle: Boolean = false,
    ): Map<PlexSource, LibraryPage> {
        val targets = sections.getValue(section.id)
        return read(targets.keys) { source ->
            val before = previous?.pages?.get(source)
            if (before != null && before.nextOffset == null) return@read before
            val local = targets.getValue(source)
            // Collection and genre keys are local to PMS. Resolve the chosen label on each machine.
            val filters =
                if (!combined) {
                    query.filters
                } else {
                    query.filters.mapValues { (filter, choice) ->
                        source.server.libraryChoices(local, filter).firstOrNull { it.label == choice.label }
                            ?: return@read LibraryPage(emptyList(), null)
                    }
                }
            source.server.libraryPage(local, before, query.copy(filters = filters), shuffle)
        }
    }

    suspend fun mergeLibraryCopies(page: ShelfPage): ShelfPage =
        ShelfPage(
            read(page.pages.keys) { it.server.mergeLibraryCopies(page.pages.getValue(it)) },
            page.query,
        )

    fun collectionSize(cardId: String): Int {
        val single = sources.singleOrNull()?.takeIf { it.name == null }
        if (single != null) return single.server.collectionSize(cardId)
        val server = requireNotNull(shelf.server(cardId.substringBefore(':')))
        return server.collectionSize(cardId.substringAfter(':'))
    }
}
