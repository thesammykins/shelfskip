package com.sammykins.player.plex

import com.sammykins.player.model.Artwork
import com.sammykins.player.model.CatalogSource
import com.sammykins.player.model.Hub
import com.sammykins.player.model.SearchResults
import com.sammykins.player.model.Title
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InterruptedIOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Number names by machine, never by response order. Reserve the name of the filter itself. */
internal fun Map<PlexScope, String>.serverLabels(): Map<PlexScope, String> {
    val names = mapValues { it.value.trim().ifEmpty { "Plex" } }
    val used = mutableSetOf("all servers")
    val ordered = names.keys.sortedBy { it.machine }
    val groups = ordered.groupBy { names.getValue(it).lowercase() }
    val labels =
        ordered.associateWith { scope ->
            val name = names.getValue(scope)
            val group = groups.getValue(name.lowercase())
            var number = group.indexOf(scope) + 1
            var label = if (group.size == 1) name else "$name $number"
            while (!used.add(label.lowercase())) label = "$name ${++number}"
            label
        }
    return keys.associateWith(labels::getValue)
}

@ConsistentCopyVisibility
data class PlexSource internal constructor(
    val server: PlexServer,
    val name: String? = null,
    private val directory: PlexDirectory? = null,
) {
    private val source = name?.let { CatalogSource(server.storageId, it) }
    private val scope = requireNotNull(PlexScope.read(server.storageId))

    fun active(): Boolean = directory == null || directory.server(scope) === server

    /** Project only after this machine has resolved its copies, bookmarks and original part. */
    fun card(title: Title): Title {
        if (source == null) return title
        return title.copy(
            source = source,
            poster = title.poster?.copy(sourceId = source.storageId),
            backdrop = title.backdrop?.copy(sourceId = source.storageId),
            still = title.still?.copy(sourceId = source.storageId),
            logo = title.logo?.copy(sourceId = source.storageId),
        )
    }

    fun card(found: SearchResults) =
        SearchResults(
            found.titles.distinctBy { it.id }.map(::card),
            groups =
                found.groups.map {
                    it.copy(
                        photo = it.photo?.copy(sourceId = source?.storageId),
                        source = source,
                    )
                },
        )

    suspend fun failed(error: Exception) {
        currentCoroutineContext().ensureActive()
        if (error is IOException) directory?.unavailable(server, error)
    }
}

/** One immutable selection. An unavailable selection has no routes, including when another server works. */
@ConsistentCopyVisibility
data class PlexShelf internal constructor(
    val sources: List<PlexSource>,
    val connecting: Boolean = false,
    /** The storage ID of every server the viewer chose, answering or not. */
    val members: List<String> = sources.map { it.server.storageId },
) {
    constructor(server: PlexServer) : this(listOf(PlexSource(server)))

    internal val several get() = members.size > 1

    fun server(sourceId: String?): PlexServer? =
        sources
            .singleOrNull { if (sourceId == null) it.name == null else it.server.storageId == sourceId }
            ?.takeIf { it.active() }
            ?.server

    fun artwork(
        art: Artwork,
        width: Int,
        height: Int,
    ): String? = server(art.sourceId)?.artworkUrl(art, width, height)?.toString()

    fun hubs(rows: Map<PlexSource, List<Hub>>): List<Hub> =
        sources
            .filter { it.active() }
            .flatMap { source ->
                rows[source].orEmpty().map { it.copy(titles = it.titles.map(source::card)) }
            }.groupBy { it.id }
            .values
            .map { group ->
                val first = group.first()
                val titles = group.flatMap { it.titles }.distinctBy { it.cardId }
                first.copy(
                    more = group.any { it.more },
                    titles =
                        if (group.size > 1 && first.id == "continueWatching") {
                            titles.sortedByDescending { it.lastViewedAtMs }
                        } else {
                            titles
                        },
                )
            }.sortedBy { it.id != "continueWatching" }

    suspend fun watchlistTitles(): List<Title> {
        val found = sources.readEach(several) { it.server.watchlistTitles() }
        if (found.isEmpty()) throw IOException("No Plex server answered")
        return found.flatMap { (source, titles) -> titles.map(source::card) }
    }

    private val viewer get() = sources.firstOrNull { it.active() }?.server

    /** Whether this viewer may look for titles beyond their servers. */
    fun mayDescribe(): Boolean = viewer?.mayDescribe() == true

    /**
     * Up to five films and series that fit [description]. Its words go to Wikipedia, and nothing else about the viewer
     * does. A title on one of these servers is that server's copy. The rest are unavailable.
     */
    suspend fun describe(description: String): List<Title> {
        val found = viewer?.described(description, 5) ?: return emptyList()
        val guids = found.mapNotNull { it.guid }
        val owned =
            withContext(Dispatchers.IO) {
                sources.filter { it.active() }.map { source ->
                    // A server that doesn't answer can't open its copy either.
                    val copies = runCatching { source.server.owned(guids) }.getOrDefault(emptyMap())
                    copies.mapValues { source.card(it.value) }
                }
            }
        return found.map { title -> owned.firstNotNullOfOrNull { it[title.guid] } ?: title }
    }

    /** Publish matches as each server answers. Never wait for a timeout to display another server. */
    fun search(query: String): Flow<SearchResults> =
        flow {
            val results = mutableMapOf<PlexSource, SearchResults>()
            channelFlow {
                for (source in sources) {
                    launch {
                        val found =
                            try {
                                source.server.search(query)
                            } catch (error: IOException) {
                                if (source.name == null) throw error
                                source.failed(error)
                                SearchResults(emptyList())
                            }
                        send(source to found)
                    }
                }
            }.collect { (source, found) ->
                results[source] = source.card(found)
                val visible = sources.filter { it.active() }.mapNotNull { results[it] }
                val titles = visible.flatMap { it.titles }
                val groups = visible.flatMap { it.groups }
                if (titles.isNotEmpty() || groups.isNotEmpty() || results.size == sources.size) {
                    emit(SearchResults(titles, groups = groups))
                }
            }
        }
}

internal const val HUB_PAGE = 60

/** How long a server that says nothing gets before the others go on without it. */
internal val PATIENCE = 30.seconds

/**
 * No reply, rather than a refusal. A server waking its disks looks like this. A name with several addresses reports
 * the first to fail, and the others as suppressed.
 */
internal val Throwable.silent: Boolean
    get() = this is InterruptedIOException || (this is ServerUnreachable && silent) || suppressed.any { it.silent }

/** What [load] reads, or null once this server can't answer. [patience] is for reads nobody is waiting on. */
internal suspend fun <T : Any> PlexSource.read(
    patience: Duration,
    load: suspend (PlexSource) -> T,
): T? {
    val until = System.nanoTime() + patience.inWholeNanoseconds
    while (active()) {
        try {
            return load(this)
        } catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            if (error.silent && System.nanoTime() < until) continue
            failed(error)
            return null
        }
    }
    return null
}

/** Ask every server at once. With several, one that can't answer is left out. */
internal suspend fun <T : Any> Collection<PlexSource>.readEach(
    several: Boolean,
    patience: Duration = Duration.ZERO,
    load: suspend (PlexSource) -> T,
): Map<PlexSource, T> =
    coroutineScope {
        map { source ->
            async(Dispatchers.IO) {
                if (several) return@async source.read(patience, load)?.let { source to it }
                if (!source.active()) return@async null
                try {
                    source to load(source)
                } catch (error: IOException) {
                    source.failed(error)
                    throw error
                }
            }
        }.awaitAll().filterNotNull().toMap()
    }

/** Every title of one Home shelf, server by server like Home. */
class PlexHubListing(
    private val shelf: PlexShelf,
    private val id: String,
) {
    private val several = shelf.sources.size > 1

    // Each server with titles left, and its link to the shelf.
    private var links = emptyMap<PlexSource, String>()

    suspend fun page(start: Int = 0): LibraryPage {
        if (start == 0) {
            val found = shelf.sources.readEach(several) { it.server.hubKey(id).orEmpty() }
            if (found.isEmpty()) throw IOException("No Plex server answered")
            links = found.filterValues { it.isNotEmpty() }
        }
        val pages = links.keys.readEach(several) { it.server.hubPage(id, links.getValue(it), start) }
        if (pages.isEmpty() && links.isNotEmpty()) throw IOException("No Plex server answered")
        links = links.filterKeys { pages[it]?.nextOffset != null }
        val titles = pages.flatMap { (source, page) -> page.titles.map(source::card) }
        return LibraryPage(titles, (start + HUB_PAGE).takeIf { links.isNotEmpty() })
    }
}
