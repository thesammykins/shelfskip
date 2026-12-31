package com.sammykins.player.feature.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ChoiceMenu
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.LibraryListing
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.CatalogSource
import com.sammykins.player.model.LibraryQuery
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.LibrarySort
import com.sammykins.player.model.PairedCopy
import com.sammykins.player.model.PairedProvider
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.pairedTitles
import com.sammykins.player.plex.LibraryPage
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** What a Library page needs to show a paired library as one. [native] is the server the viewer is on. */
class PairedShelf(
    val pairing: LibraryPairs,
    val plex: PlexServer?,
    val jellyfin: Jellyfin?,
    val native: PairedProvider,
    /** Looks for the other server again after it stopped answering. */
    val reconnect: () -> Unit = {},
    /** Opens one title. The first copy is the one to show; the rest are its copies on the other server. */
    val open: (List<PairedCopy>, PreferredCopy) -> Unit,
)

private fun PairedShelf.storageId(provider: PairedProvider) =
    if (provider == PairedProvider.Plex) plex?.storageId else jellyfin?.storageId

internal class PairedPage(
    val state: LibraryState,
    val actions: List<ButtonAction>,
    val artwork: (Artwork, Int, Int) -> String?,
    val open: (Title) -> Unit,
)

/** One small page from each server puts posters on screen. The rest follows in larger ones. */
private const val FIRST_PAGE = 60
private const val NEXT_PAGE = 500

/** One server's titles as they arrive. */
private data class Arriving(
    val titles: List<Title> = emptyList(),
    val done: Boolean = false,
    val failed: Boolean = false,
)

private suspend fun readPlex(
    plex: PlexServer?,
    pair: LibraryPair,
    query: LibraryQuery,
    emit: (Arriving) -> Unit,
) {
    var titles = emptyList<Title>()
    val read =
        plex != null &&
            readSource {
                var page: LibraryPage? = null
                do {
                    val limit = if (page == null) FIRST_PAGE else NEXT_PAGE
                    val next = plex.libraryPage(pair.plex, page, query, limit = limit)
                    titles = titles + next.titles
                    emit(Arriving(titles, done = next.nextOffset == null))
                    page = next
                } while (next.nextOffset != null)
            } is SourceRead.Ready
    if (!read) emit(Arriving(titles, done = true, failed = true))
}

private suspend fun readJellyfin(
    jellyfin: Jellyfin?,
    pair: LibraryPair,
    query: LibraryQuery,
    emit: (Arriving) -> Unit,
) {
    var titles = emptyList<Title>()
    val read =
        jellyfin != null &&
            readSource {
                jellyfin.checkViewer()
                val listing = LibraryListing(jellyfin, pair.jellyfin, query)
                var start: Int? = 0
                while (start != null) {
                    val next = listing.page(start, limit = if (start == 0) FIRST_PAGE else NEXT_PAGE)
                    titles = titles + next.titles
                    start = next.nextIndex
                    emit(Arriving(titles, done = start == null))
                }
            } is SourceRead.Ready
    if (!read) emit(Arriving(titles, done = true, failed = true))
}

private val Title.year get() =
    when (val kind = kind) {
        is TitleKind.Movie -> kind.year
        is TitleKind.Show -> kind.year
        else -> null
    }

private fun String.sortName() = lowercase().removePrefix("the ").removePrefix("an ").removePrefix("a ")

/** Merges by title or year. Other orders aren't comparable across servers, so keep each server's own order. */
private fun merge(
    plex: List<Title>,
    jellyfin: List<Title>,
    query: LibraryQuery,
    preferred: PairedProvider,
): List<List<PairedCopy>> {
    val rank = HashMap<Title, Int>()
    plex.forEachIndexed { index, title -> rank[title] = index }
    jellyfin.forEachIndexed { index, title -> rank.merge(title, index, ::minOf) }
    val cards =
        pairedTitles(plex, jellyfin).map { copies ->
            // Resume comes first, then the server the viewer prefers for this pair.
            val resume =
                copies
                    .filter { it.title.offsetMs > 0 }
                    .maxByOrNull { it.title.lastViewedAtMs ?: 0 }
            val first = resume ?: copies.find { it.provider == preferred } ?: copies.first()
            listOf(first) + (copies - first)
        }
    val order: Comparator<List<PairedCopy>> =
        when (query.sort) {
            LibrarySort.Title -> {
                compareBy {
                    it
                        .first()
                        .title.name
                        .sortName()
                }
            }

            LibrarySort.Released -> {
                compareBy { it.first().title.year ?: 0 }
            }

            else -> {
                compareBy { copies -> copies.minOf { rank.getValue(it.title) } }
            }
        }
    val descending = query.descending && (query.sort == LibrarySort.Title || query.sort == LibrarySort.Released)
    return cards.sortedWith(if (descending) order.reversed() else order)
}

/** The page for a paired library, or null to show [state] as it is. */
@Composable
internal fun pairedPage(
    shelf: PairedShelf?,
    state: LibraryState,
    artwork: (Artwork, Int, Int) -> String?,
    /** Whether the page is [LibraryPair]'s library on the viewer's own server, and nothing else. */
    matches: (LibrarySection, LibraryPair) -> Boolean,
): PairedPage? {
    if (shelf == null || state !is LibraryState.Browse) return null
    val pair = shelf.pairing.pairs.find { matches(state.section, it) } ?: return null
    // Genre and collection keys belong to one server, so a filtered page stays on the viewer's own.
    if (state.query.filters.isNotEmpty()) return null
    var only by rememberSaveable(pair.plex.id) { mutableStateOf<PairedProvider?>(null) }
    var choosing by remember(pair) { mutableStateOf(false) }
    var attempt by remember(pair) { mutableIntStateOf(0) }
    var plex by remember(pair, state.query, shelf.plex) { mutableStateOf(Arriving()) }
    var jellyfin by remember(pair, state.query, shelf.jellyfin) { mutableStateOf(Arriving()) }
    LaunchedEffect(pair, state.query, shelf.plex, shelf.jellyfin, attempt) {
        coroutineScope {
            launch { readPlex(shelf.plex, pair, state.query) { plex = it } }
            launch { readJellyfin(shelf.jellyfin, pair, state.query) { jellyfin = it } }
        }
    }
    val preferred =
        when (pair.preferred) {
            PreferredCopy.Plex -> PairedProvider.Plex
            PreferredCopy.Jellyfin -> PairedProvider.Jellyfin
            PreferredCopy.Best -> shelf.native
        }
    val providers = remember(shelf.plex, shelf.jellyfin) { ConcurrentHashMap<Artwork, PairedProvider>() }
    val cards by produceState(emptyList<Pair<Title, List<PairedCopy>>>(), pair, state.query, only, preferred) {
        // Finish each merge before taking the newest pages. Restarting it on every page could show nothing for ages.
        snapshotFlow { plex to jellyfin }.conflate().collect { (plex, jellyfin) ->
            value =
                withContext(Dispatchers.Default) {
                    merge(
                        plex.titles.takeUnless { only == PairedProvider.Jellyfin }.orEmpty(),
                        jellyfin.titles.takeUnless { only == PairedProvider.Plex }.orEmpty(),
                        state.query,
                        preferred,
                    ).map { copies ->
                        val first = copies.first()
                        first.title.poster?.let { providers[it] = first.provider }
                        val storage = shelf.storageId(first.provider)
                        // Two servers can use the same ID, so each card says which one it came from.
                        first.title.copy(source = CatalogSource(storage.orEmpty(), first.provider.name)) to copies
                    }
                }
        }
    }
    val titles = cards.map { it.first }
    val done = plex.done && jellyfin.done
    val page =
        when {
            titles.isNotEmpty() -> LibraryState.Page.Titles(titles, LibraryState.More.End)
            done -> LibraryState.Page.Empty
            else -> LibraryState.Page.Loading
        }
    val label = only?.let { "${it.name} only" } ?: "Plex and Jellyfin"
    val actions =
        buildList {
            add(ButtonAction(label, { choosing = true }))
            val away =
                listOfNotNull("Plex".takeIf { plex.failed }, "Jellyfin".takeIf { jellyfin.failed })
            if (away.isNotEmpty()) {
                add(
                    ButtonAction("${away.joinToString(" and ")} isn’t answering · Retry", {
                        shelf.reconnect()
                        attempt++
                    }),
                )
            }
        }
    if (choosing) {
        PlayerDialog({ choosing = false }) {
            val choices = listOf(null, PairedProvider.Plex, PairedProvider.Jellyfin)
            ChoiceMenu("Show", choices, only, { it?.name ?: "Plex and Jellyfin" }) {
                only = it
                choosing = false
            }
        }
    }
    return PairedPage(
        state.copy(page = page),
        actions,
        { art, width, height ->
            when (providers[art]) {
                PairedProvider.Plex -> shelf.plex?.artworkUrl(art, width, height)?.toString()
                PairedProvider.Jellyfin -> shelf.jellyfin?.artworkUrl(art, width, height)?.toString()
                null -> artwork(art, width, height)
            }
        },
    ) { title -> cards.find { it.first.cardId == title.cardId }?.let { shelf.open(it.second, pair.preferred) } }
}
