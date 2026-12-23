package com.sammykins.player.plex

import com.sammykins.player.model.Artwork
import com.sammykins.player.model.CatalogSource
import com.sammykins.player.model.Hub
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
import java.io.IOException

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
        )
    }

    suspend fun failed(error: Exception) {
        currentCoroutineContext().ensureActive()
        if (error is IOException) directory?.unavailable(server, error)
    }
}

/** One immutable selection. An unavailable selection has no routes, including when another server works. */
@ConsistentCopyVisibility
data class PlexShelf internal constructor(
    val sources: List<PlexSource>,
    val failures: List<String> = emptyList(),
    val connecting: Boolean = false,
) {
    constructor(server: PlexServer) : this(listOf(PlexSource(server)))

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

    fun watchlistTitles(): List<Title> =
        sources.filter { it.active() }.flatMap { source -> source.server.watchlistTitles().map(source::card) }

    /** Publish matches as each server answers. Never wait for a timeout to display another server. */
    fun search(query: String): Flow<List<Title>> =
        flow {
            val results = mutableMapOf<PlexSource, List<Title>>()
            channelFlow {
                for (source in sources) {
                    launch {
                        val titles =
                            try {
                                source.server.search(query)
                            } catch (error: IOException) {
                                if (source.name == null) throw error
                                source.failed(error)
                                emptyList()
                            }
                        send(source to titles)
                    }
                }
            }.collect { (source, titles) ->
                results[source] = titles.distinctBy { it.id }.map(source::card)
                val visible = sources.filter { it.active() }.flatMap { results[it].orEmpty() }
                if (visible.isNotEmpty() || results.size == sources.size) emit(visible)
            }
        }
}

internal const val HUB_PAGE = 60

/** Ask every server at once. With several, one that can't answer is left out. */
internal suspend fun <T : Any> Collection<PlexSource>.readEach(
    several: Boolean,
    load: suspend (PlexSource) -> T,
): Map<PlexSource, T> =
    coroutineScope {
        map { source ->
            async(Dispatchers.IO) {
                if (!source.active()) return@async null
                try {
                    source to load(source)
                } catch (error: IOException) {
                    source.failed(error)
                    if (!several) throw error
                    null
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
