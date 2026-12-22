package com.sammykins.player.plex

import com.sammykins.player.model.Artwork
import com.sammykins.player.model.CatalogSource
import com.sammykins.player.model.Hub
import com.sammykins.player.model.Title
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
                    titles =
                        if (group.size > 1 && first.id == "continueWatching") {
                            titles.sortedByDescending { it.lastViewedAtMs }
                        } else {
                            titles
                        },
                )
            }.sortedBy { it.id != "continueWatching" }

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
