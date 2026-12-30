package com.sammykins.player.feature.home

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.LibraryListing
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Destination
import com.sammykins.player.model.Hub
import com.sammykins.player.model.Title
import com.sammykins.player.model.destination
import com.sammykins.player.plex.PlexHubListing
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.plex.PlexShelf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything on one shelf. Coming back from a title reads it again, as far as it had been scrolled. */
internal class ShelfModel(
    private val shelf: Hub,
) : ViewModel() {
    var state by mutableStateOf<HomeState>(HomeState.Loading)
        private set
    var returnTo: ShelfPosition? = null
    private var read: ReadShelf = { emptyList<Title>() to null }
    private var next: Int? = null
    private var lastStart = 0
    private var refreshing: Job? = null
    private var nextPage: Job? = null

    fun refresh(source: ReadShelf) {
        val waiting = nextPage?.isActive == true
        nextPage?.cancel()
        refreshing?.cancel()
        if (state !is HomeState.Hubs) state = HomeState.Loading
        read = source
        refreshing =
            viewModelScope.launch {
                load {
                    val titles = mutableListOf<Title>()
                    var last = 0
                    var start: Int? = 0
                    while (start != null && start <= lastStart) {
                        last = start
                        val (page, following) = read(start)
                        titles += page
                        start = following
                    }
                    lastStart = last
                    show(titles, start)
                }
                if (waiting) more()
            }
    }

    /** The grid asks once as its end comes into view, so a failed page has to try again by itself. */
    fun more() {
        if (next == null || nextPage?.isActive == true) return
        nextPage =
            viewModelScope.launch {
                refreshing?.join()
                for (wait in listOf(0L, 5_000L, 15_000L)) {
                    delay(wait)
                    val start = next ?: return@launch
                    val loaded =
                        load {
                            val (page, following) = read(start)
                            lastStart = start
                            show(
                                (state as? HomeState.Hubs)
                                    ?.hubs
                                    ?.single()
                                    ?.titles
                                    .orEmpty() + page,
                                following,
                            )
                        }
                    if (loaded) return@launch
                }
            }
    }

    private suspend fun load(block: suspend () -> Unit): Boolean =
        try {
            block()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Shelf", "Can't read the shelf: ${e.javaClass.simpleName}")
            if (state !is HomeState.Hubs) state = HomeState.Error
            false
        }

    private fun show(
        titles: List<Title>,
        following: Int?,
    ) {
        next = following
        val shown = titles.filter { it.destination != null }.distinctBy { it.cardId }
        state = if (shown.isEmpty()) HomeState.Empty else HomeState.Hubs(listOf(shelf.copy(titles = shown)))
    }
}

/** [shelf] names the page; its titles are read from the servers. */
@Composable
fun ShelfRoute(
    plex: PlexShelf,
    shelf: Hub,
    destinations: List<NavDestination>,
    onSelect: (Int) -> Unit,
    preferences: HomePreferences,
    onOpen: (PlexServer, Destination) -> Unit,
) {
    val source: ReadShelf =
        remember(plex, shelf.id) {
            preferences.layout.views
                .find { it.id == shelf.id }
                ?.let { return@remember plex.titles(it, preferences.storageId) }
            val listing = PlexHubListing(plex, shelf.id)
            val read: ReadShelf = { start ->
                if (shelf.id == WATCHLIST) {
                    plex.watchlistTitles() to null
                } else {
                    listing.page(start).let { it.titles to it.nextOffset }
                }
            }
            read
        }
    ShelfPage(shelf, source, 0, destinations, onSelect, plex::artwork, "Plex") { destination ->
        plex.server(destination.sourceId)?.let { onOpen(it, destination) }
    }
}

@Composable
fun JellyfinShelf(
    server: Jellyfin,
    shelf: Hub,
    destinations: List<NavDestination>,
    onSelect: (Int) -> Unit,
    onOpen: (Destination) -> Unit,
    playbackRevision: Int,
    preferences: HomePreferences,
) {
    val source: ReadShelf =
        remember(server, shelf.id, shelf.order) {
            preferences.layout.views
                .find { it.id == shelf.id }
                ?.let { return@remember server.titles(it) }
            // The heading names the order, so the page reads the one it names.
            val order = ShelfOrder.entries.find { it.label == shelf.order } ?: ShelfOrder.Added
            val read: ReadShelf = { start ->
                withContext(Dispatchers.IO) {
                    if (shelf.id == NEXT_UP) {
                        server.nextUp { server.resume() } to null
                    } else {
                        val library = server.libraries().single { it.id == shelf.id }
                        LibraryListing(server, library, order.query).page(start).let { it.titles to it.nextIndex }
                    }
                }
            }
            read
        }
    val artwork = { art: Artwork, w: Int, h: Int -> server.artworkUrl(art, w, h).toString() }
    ShelfPage(shelf, source, playbackRevision, destinations, onSelect, artwork, "Jellyfin", onOpen)
}

@Composable
private fun ShelfPage(
    shelf: Hub,
    source: ReadShelf,
    revision: Int,
    destinations: List<NavDestination>,
    onSelect: (Int) -> Unit,
    artwork: (Artwork, Int, Int) -> String?,
    provider: String,
    onOpen: (Destination) -> Unit,
) {
    val model = viewModel { ShelfModel(shelf) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(model, source, revision, retry) { model.refresh(source) }
    HomeScreen(
        state = model.state,
        destinations = destinations,
        selected = 0,
        onSelect = onSelect,
        onRetry = { retry++ },
        restore = remember(model) { model.returnTo },
        artwork = artwork,
        onOpenTitle = { title, card ->
            title.destination?.let {
                model.returnTo = card
                onOpen(it)
            }
        },
        onResume = { _, _ -> },
        grid = true,
        onNearEnd = model::more,
        emptyMessage = "Nothing on this shelf now",
        provider = provider,
        opened = true,
    )
}
