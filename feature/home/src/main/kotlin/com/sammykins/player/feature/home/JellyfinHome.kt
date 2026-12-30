package com.sammykins.player.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.HomeArrival
import com.sammykins.player.core.designsystem.KeepFresh
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.OpeningHome
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.LibraryListing
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Destination
import com.sammykins.player.model.Hub
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.Title
import com.sammykins.player.model.seriesDestination
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.minutes

private class JellyfinHomeModel : ViewModel() {
    var state by mutableStateOf<HomeState>(HomeState.Loading)
    var returnTo: ShelfPosition? = null

    /** Home hides an empty shelf, but the editor needs it: Unwatched can empty a library that A–Z fills. */
    var shelves by mutableStateOf(emptyList<Hub>())
        private set

    /** [keepOrder] leaves the cards on screen where they are, for a read the viewer didn't ask for. */
    suspend fun refresh(
        server: Jellyfin,
        layout: HomeLayout,
        keepOrder: Boolean,
    ) {
        repeat(2) { attempt ->
            if (attempt > 0) delay(15_000)
            val previous = shelves
            val (next, read, retry) = withContext(Dispatchers.IO) { server.loadHome(previous, layout) }
            val shown = (state as? HomeState.Hubs)?.hubs
            state =
                if (keepOrder && shown != null &&
                    next is HomeState.Hubs
                ) {
                    HomeState.Hubs(next.hubs.keepingOrder(shown))
                } else {
                    next
                }
            shelves = read
            if (!retry) return
        }
    }
}

/** Every shelf is read at once, so a slow library holds up only itself. */
private suspend fun Jellyfin.loadHome(
    previous: List<Hub>,
    layout: HomeLayout,
): Triple<HomeState, List<Hub>, Boolean> {
    // Only ever set, and read once every shelf has finished.
    var failed = false
    var retry = false

    suspend fun <T> read(
        fallback: () -> List<T>,
        fetch: suspend () -> List<T>,
    ): List<T> =
        try {
            fetch()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
            // An empty response or withdrawn access must never revive an old shelf.
            if (e.outage()) {
                retry = true
                fallback()
            } else {
                emptyList()
            }
        }

    suspend fun section(library: LibrarySection): List<Hub> =
        // During an outage the old titles stay under the order they were read in.
        read({ previous.filter { it.id == library.id } }) {
            val order = layout.shelf(library.id).order
            val page = LibraryListing(this, library, order.query).page()
            val titles = page.titles.take(20)
            val more = page.nextIndex != null || page.titles.size > titles.size
            listOf(Hub(library.id, library.name, titles, order.label, more))
        }

    val shelves =
        coroutineScope {
            val resume =
                async {
                    read({ previous.filter { it.id == CONTINUE_WATCHING } }) {
                        listOf(Hub(CONTINUE_WATCHING, "Continue Watching", resume()))
                    }
                }
            val nextUp =
                async {
                    read({ previous.filter { it.id == NEXT_UP } }) {
                        listOf(Hub(NEXT_UP, "Next Up", nextUp { resume.await().flatMap { it.titles } }))
                    }
                }
            var missed = emptyList<Hub>()
            val libraries =
                read({
                    missed = previous.filterNot { it.id == CONTINUE_WATCHING || it.id == NEXT_UP }
                    emptyList()
                }) { libraries() }
            val sections = libraries.map { async { section(it) } }.awaitAll().flatten()
            resume.await() + nextUp.await() + missed + sections
        }
    val hubs = shelves.filter { it.titles.isNotEmpty() }
    val state =
        when {
            hubs.isNotEmpty() -> HomeState.Hubs(hubs)
            failed -> HomeState.Error
            else -> HomeState.Empty
        }
    return Triple(state, shelves, retry)
}

@Composable
fun JellyfinHome(
    server: Jellyfin,
    destinations: List<NavDestination>,
    onSelect: (Int) -> Unit,
    onOpen: (Title) -> Unit,
    preferences: HomePreferences,
    playbackRevision: Int,
    onSeeAll: (Hub) -> Unit,
    onSeries: (Destination.Details) -> Unit,
    arrival: HomeArrival? = null,
    live: HomeLive? = null,
    onResume: (Title) -> Unit,
) {
    val model = viewModel(key = server.storageId) { JellyfinHomeModel() }
    var retry by remember { mutableStateOf(false) }
    val layout = preferences.layout
    KeepFresh(
        server,
        retry,
        playbackRevision,
        every = 2.minutes,
    ) { again -> model.refresh(server, layout, keepOrder = again) }
    val shelves = model.shelves
    val suggested = suggestedModel(server.storageId)
    val includeSuggested = layout.shelf(SUGGESTED).visible
    if (includeSuggested) {
        // The shelves come first. Suggestions follow once they are on screen.
        LaunchedEffect(suggested, model.state is HomeState.Hubs, retry, playbackRevision) {
            if (model.state is HomeState.Hubs) suggested.refresh(server.tastes())
        }
    }
    val state = model.state.withSuggested(suggested.hub.takeIf { includeSuggested })
    val channels = rememberLiveShelf(live, layout)
    LaunchedEffect(preferences, shelves, channels) {
        if (shelves.isNotEmpty() || channels != null) preferences.discover(shelves.withLive(channels))
    }
    val ready = model.state is HomeState.Hubs || model.state == HomeState.Empty
    val pinned = pinnedShelves(server.storageId, server, layout, ready, retry to playbackRevision, server::titles)
    val all =
        remember(state, channels, layout.removed, pinned) {
            state.kept(layout).withPinned(pinned).withLive(channels)
        }
    // Jellyfin has no request for this. The layout hides the card on this device.
    val removal = remember(model, preferences) { Removal(preferences, model.viewModelScope) {} }
    FinishRemoval(removal)
    val display =
        remember(all, layout) {
            if (all !is HomeState.Hubs) return@remember all
            val visible =
                layout.display(all.hubs).map { hub ->
                    // A series poster can carry lettering that the wide hero crops behind Resume.
                    if (hub.id == CONTINUE_WATCHING && layout.shelf(hub.id).wide) {
                        hub.copy(titles = hub.titles.map { it.copy(poster = null) })
                    } else {
                        hub
                    }
                }
            if (visible.isEmpty()) HomeState.Empty else HomeState.Hubs(visible)
        }
    val artwork = { art: Artwork, w: Int, h: Int -> server.artworkUrl(art, w, h).toString() }
    OpeningHome(
        arrival,
        loading = display == HomeState.Loading,
        hasTitles = display is HomeState.Hubs,
        cacheOnly = false,
        posters = rememberSetupPosters(display, arrival, artwork),
    ) { frame ->
        HomeScreen(
            display,
            destinations,
            0,
            onSelect,
            { retry = !retry },
            model.returnTo,
            artwork,
            { title, card ->
                model.returnTo = card
                onOpen(title)
            },
            { title, card ->
                model.returnTo = card
                onResume(title)
            },
            onSeeAll = { hub, card ->
                model.returnTo = card
                onSeeAll(hub)
            },
            provider = "Jellyfin",
            layout = layout,
            emptyMessage =
                "Choose Home shelves in More → Settings → Appearance".takeIf {
                    all is HomeState.Hubs || shelves.any { layout.shelf(it.id).order == ShelfOrder.Unwatched }
                },
            firstFrame = frame,
            live = channels,
            onWatch = { channel, card ->
                model.returnTo = card
                channels?.onWatch?.invoke(channel)
            },
            removal = removal,
            onSeries = { title, card ->
                title.seriesDestination?.let {
                    model.returnTo = card
                    onSeries(it)
                }
            },
        )
    }
}
