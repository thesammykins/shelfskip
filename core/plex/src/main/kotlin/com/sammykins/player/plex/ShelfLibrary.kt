package com.sammykins.player.plex

import com.sammykins.player.model.LibraryChoice
import com.sammykins.player.model.LibraryFilter
import com.sammykins.player.model.LibraryQuery
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.LibrarySort
import com.sammykins.player.model.QUEUE_LIMIT
import com.sammykins.player.model.SectionKind
import com.sammykins.player.model.Title
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/** What a library shows at a time. */
internal const val LIBRARY_PAGE = 60

/** The most to read at once when catching up with titles already loaded. */
private const val LARGE_PAGE = 480

/** A cursor and copy index belong to exactly one server, even for an All Movies query. */
class ShelfPage internal constructor(
    internal val pages: Map<PlexSource, LibraryPage>,
    internal val query: LibraryQuery,
) {
    /** Before any server has answered. */
    constructor(query: LibraryQuery) : this(emptyMap(), query)

    val loadedCount = pages.values.sumOf { it.loadedCount }
    val nextOffset = loadedCount.takeIf { pages.values.any { it.nextOffset != null } }
    val titles: List<Title> = merged()
    val sources get() = pages.keys

    /** This page once [source] has [page], which can come long after the others. */
    fun with(
        source: PlexSource,
        page: LibraryPage,
    ) = ShelfPage(pages + (source to page), query)

    /** Only what [sources] sent. */
    fun within(sources: Collection<PlexSource>) =
        if (sources.containsAll(pages.keys)) this else ShelfPage(pages.filterKeys { it in sources }, query)

    /** Takes [matched] unless more of [source] has loaded since [before]. */
    fun matched(
        source: PlexSource,
        before: ShelfPage,
        matched: LibraryPage,
    ) = if (pages[source] === before.pages[source]) with(source, matched) else this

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
        val byTitle =
            compareBy<Title, String>(String.CASE_INSENSITIVE_ORDER) { records[it.cardId]?.sortTitle ?: it.name }
        val byField =
            when (query.sort) {
                LibrarySort.Title -> byTitle
                LibrarySort.Added -> compareBy { title: Title -> records[title.cardId]?.added }
                LibrarySort.Released -> compareBy { title: Title -> records[title.cardId]?.released }
                LibrarySort.Rating -> compareBy { title: Title -> records[title.cardId]?.rating }
                LibrarySort.LastWatched -> compareBy(Title::lastViewedAtMs)
            }.let { if (query.descending) it.reversed() else it }
        val order = if (query.sort == LibrarySort.Released) byField.then(byTitle) else byField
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

/**
 * The last section of each kind is that machine's combined view. Keep its pinned libraries separate. Section IDs
 * depend on the servers the viewer chose, not on which of them answer, so one can come and go.
 */
class ShelfLibrary(
    shelf: PlexShelf,
) {
    private val shelves = MutableStateFlow(shelf)
    private val combined = shelf.several

    @Volatile
    private var listed = emptyMap<PlexSource, List<LibrarySection>>()

    // Servers whose first page is still on its way. Nothing else waits for them.
    private val arriving = ConcurrentHashMap<PlexSource, Any>()
    val sources get() = shelves.value.sources

    @OptIn(ExperimentalCoroutinesApi::class)
    val viewingProgressChanges =
        shelves.flatMapLatest { it.sources.map { source -> source.server.viewingProgressChanges }.merge() }

    /** The same servers after one came back, moved or stopped answering. */
    @Synchronized
    fun connect(shelf: PlexShelf) {
        shelves.value = shelf
        listed = listed.filterKeys { it in shelf.sources }
    }

    suspend fun sections() {
        (sources - arriving.keys).readEach(combined, PATIENCE) { it.server.sections() }
    }

    suspend fun browseSections(patient: Boolean = false): List<LibrarySection> {
        val answers =
            (sources - arriving.keys).readEach(combined, if (patient) PATIENCE else Duration.ZERO) {
                it.server.browseSections()
            }
        if (answers.isEmpty()) throw IOException("No Plex server answered")
        synchronized(this) { listed = listed.filterKeys(arriving::containsKey) + answers }
        return visibleSections()
    }

    /** Adds one server's libraries. False when it can't answer. */
    suspend fun browse(source: PlexSource): Boolean {
        val sections = source.patiently { it.server.browseSections() } ?: return false
        synchronized(this) { if (source in sources) listed = listed + (source to sections) }
        return true
    }

    // One server has nobody to wait for, so a failure shows at once.
    private suspend fun <T : Any> PlexSource.patiently(load: suspend (PlexSource) -> T): T? =
        withContext(Dispatchers.IO) { read(if (combined) PATIENCE else Duration.ZERO, load) }

    fun visibleSections(): List<LibrarySection> = combine().keys.toList()

    /**
     * The library a pin names. Its ID changes with the number of servers in use, so a machine's own section, written
     * `storageId:key`, also finds the combined view that holds it, and a combined view finds the only server's.
     */
    fun section(id: String?): LibrarySection? {
        val sections = combine()
        return sections.keys.find { it.id == id }
            ?: sections.entries
                .lastOrNull { (section, held) ->
                    (!combined && id == "all:${section.kind}") ||
                        held.any { (source, local) -> id == "${source.server.storageId}:${local.id}" }
                }?.key
    }

    /** The servers that hold [section], among those that have listed their libraries. */
    fun holders(section: LibrarySection): Set<PlexSource> = local(section).keys

    /** Whether [section] shows only the library [localId] on the server [serverId]. */
    fun isOnly(
        section: LibrarySection,
        serverId: String?,
        localId: String,
    ): Boolean {
        val (source, library) = local(section).entries.singleOrNull() ?: return false
        return source.server.storageId == serverId && library.id == localId
    }

    private fun local(section: LibrarySection): Map<PlexSource, LibrarySection> =
        combine()
            .entries
            .firstOrNull { it.key.id == section.id }
            ?.value
            .orEmpty()

    private fun targets(section: LibrarySection) = local(section).filterKeys { !isArriving(it) }

    fun isArriving(source: PlexSource) = arriving.containsKey(source)

    private fun combine(): Map<LibrarySection, Map<PlexSource, LibrarySection>> {
        val listings = listed
        val result = linkedMapOf<LibrarySection, MutableMap<PlexSource, LibrarySection>>()
        for (source in sources) {
            val list = listings[source] ?: continue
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
        return result
    }

    suspend fun scanLibrary(section: LibrarySection) {
        val targets = targets(section)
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
        val targets = targets(section)
        val choices =
            targets.keys
                .readEach(combined) { it.server.libraryChoices(targets.getValue(it), filter) }
                .values
                .flatten()
        return if (combined) choices.distinctBy { it.label }.map { LibraryChoice(it.label, it.label) } else choices
    }

    /** Reads [from] the servers in [previous], or all that hold [section] and aren't still arriving. */
    suspend fun libraryPage(
        section: LibrarySection,
        previous: ShelfPage?,
        query: LibraryQuery,
        /** Reads towards this many loaded titles in fewer, larger pages. */
        through: Int = 0,
        patient: Boolean = false,
        from: Set<PlexSource> = previous?.sources ?: targets(section).keys,
    ): ShelfPage {
        // Each server loads as many titles as it would have in screen-sized pages.
        val round = LIBRARY_PAGE * from.size.coerceAtLeast(1)
        val rounds = (through - (previous?.loadedCount ?: 0) + round - 1) / round
        val limit = (rounds * LIBRARY_PAGE).coerceIn(LIBRARY_PAGE, LARGE_PAGE)
        val patience = if (patient) PATIENCE else Duration.ZERO
        return ShelfPage(pages(section, from, previous, query, limit = limit, patience = patience), query)
    }

    /** One server's first screen of titles, or null when it can't answer. */
    suspend fun firstPage(
        section: LibrarySection,
        source: PlexSource,
        query: LibraryQuery,
    ): LibraryPage? {
        val local = local(section)[source] ?: return null
        val mark = Any()
        arriving[source] = mark
        return try {
            source.patiently { it.page(local, null, query) }
        } finally {
            arriving.remove(source, mark)
        }
    }

    /** More of one server, to catch up with where the viewer is in the others. */
    suspend fun nextPage(
        section: LibrarySection,
        source: PlexSource,
        previous: LibraryPage,
        query: LibraryQuery,
    ): LibraryPage? {
        val local = local(section)[source] ?: return null
        return source.patiently { it.page(local, previous, query, limit = LARGE_PAGE) }
    }

    /** The first titles that match [query], in its order, or some of them at random with [shuffle]. */
    suspend fun queue(
        section: LibrarySection,
        query: LibraryQuery,
        shuffle: Boolean,
    ): List<Title> {
        if (shuffle) {
            return pages(section, targets(section).keys, null, query, shuffle = true)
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
        from: Set<PlexSource>,
        previous: ShelfPage?,
        query: LibraryQuery,
        shuffle: Boolean = false,
        limit: Int = LIBRARY_PAGE,
        patience: Duration = Duration.ZERO,
    ): Map<PlexSource, LibraryPage> {
        val local = local(section)
        val pages =
            from.readEach(combined, patience) { source ->
                val before = previous?.pages?.get(source)
                if (before != null && before.nextOffset == null) return@readEach before
                source.page(local.getValue(source), before, query, shuffle, limit)
            }
        if (pages.isEmpty()) throw IOException("No Plex server answered")
        return pages
    }

    private fun PlexSource.page(
        local: LibrarySection,
        before: LibraryPage?,
        query: LibraryQuery,
        shuffle: Boolean = false,
        limit: Int = LIBRARY_PAGE,
    ): LibraryPage {
        // Collection and genre keys are local to PMS. Resolve the chosen label on each machine.
        // A view pinned from several servers has only labels.
        val filters =
            query.filters.mapValues { (filter, choice) ->
                if (!combined && choice.key != choice.label) return@mapValues choice
                server.libraryChoices(local, filter).firstOrNull { it.label == choice.label }
                    ?: return LibraryPage(emptyList(), null)
            }
        return server.libraryPage(local, before, query.copy(filters = filters), shuffle, limit)
    }

    /** One server's titles with its copies matched, or null when that fails. Optional, so never a reason to drop it. */
    suspend fun matchCopies(
        source: PlexSource,
        page: ShelfPage,
    ): LibraryPage? =
        withContext(Dispatchers.IO) {
            try {
                source.server.mergeLibraryCopies(page.pages.getValue(source))
            } catch (_: IOException) {
                null
            }
        }

    fun collectionSize(cardId: String): Int {
        val single = sources.singleOrNull()?.takeIf { it.name == null }
        if (single != null) return single.server.collectionSize(cardId)
        val server = requireNotNull(shelves.value.server(cardId.substringBefore(':')))
        return server.collectionSize(cardId.substringAfter(':'))
    }
}
