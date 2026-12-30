package com.sammykins.player.feature.home

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sammykins.player.model.Hub
import com.sammykins.player.model.Title
import com.sammykins.player.model.destination
import com.sammykins.player.plex.HomeSnapshot
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.plex.PlexSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
internal sealed interface HomeState {
    data object Loading : HomeState

    data object Error : HomeState

    /** The server answered with nothing to suggest, such as a library still being scanned. */
    data object Empty : HomeState

    /** Continue Watching first when it has titles, then the server's promoted hubs. */
    data class Hubs(
        val hubs: List<Hub>,
    ) : HomeState
}

/** Without the cards this viewer took off Continue Watching. */
internal fun HomeState.kept(layout: HomeLayout): HomeState {
    if (this !is HomeState.Hubs) return this
    val hubs = layout.kept(hubs)
    return if (hubs.isEmpty()) HomeState.Empty else HomeState.Hubs(hubs)
}

/** Titles from a place in the shelf, and where the next ones start. */
internal typealias ReadShelf = suspend (start: Int) -> Pair<List<Title>, Int?>

/** The card after a shelf's last title. It opens the rest. */
internal const val SEE_ALL = "see-all"

/** A title can appear on several shelves. If it leaves this one, take its slot or the new last card. */
internal data class ShelfPosition(
    val hubId: String,
    val titleId: String,
    val index: Int,
) {
    fun indexIn(titles: List<Title>): Int =
        titles.indexOfFirst { it.cardId == titleId }.takeIf { it >= 0 } ?: index.coerceAtMost(titles.lastIndex)

    fun indexIn(hub: Hub): Int = if (titleId == SEE_ALL && hub.more) hub.titles.size else indexIn(hub.titles)

    fun isIn(hub: Hub): Boolean = if (titleId == SEE_ALL) hub.more else hub.titles.any { it.cardId == titleId }
}

/**
 * Only what a card can open: movies, shows, episodes, seasons (which open their show), collections and
 * video playlists. Music and photo playlists are left out, and so is a hub left empty. Lazy rows key
 * cards by title, so a hub never repeats one.
 */
private fun playable(hubs: List<Hub>) =
    hubs
        .map { hub -> hub.copy(titles = hub.titles.filter { it.destination != null }.distinctBy { it.id }) }
        .filter { it.titles.isNotEmpty() }
        .distinctBy { it.id }

/**
 * Titles already on screen keep their order, so a refresh never shuffles cards in front of the viewer. A new one goes
 * where the server lists it, so the film just played or the next episode comes first.
 */
private fun <T : Any, K> List<T>.inDisplayedOrder(
    shown: List<T>,
    key: (T) -> K,
): List<T> {
    val fresh = associateBy(key)
    val placed = shown.mapNotNullTo(mutableListOf()) { fresh[key(it)] }
    val known = placed.mapTo(mutableSetOf(), key)
    forEachIndexed { index, item ->
        if (known.add(key(item))) placed.add(placed.indexOf(getOrNull(index - 1)) + 1, item)
    }
    return placed
}

/** These shelves, with those already [shown] and their cards left where they are. */
internal fun List<Hub>.keepingOrder(shown: List<Hub>): List<Hub> {
    val old = shown.associateBy { it.id }
    return inDisplayedOrder(shown, Hub::id).map { hub ->
        hub.copy(titles = hub.titles.inDisplayedOrder(old[hub.id]?.titles.orEmpty()) { it.id })
    }
}

internal class HomeViewModel(
    cached: HomeSnapshot?,
) : ViewModel() {
    private var previous = cached
    private var latest = cached?.hubs?.let(::playable)
    private val mutableState =
        MutableStateFlow<HomeState>(latest?.takeIf { it.isNotEmpty() }?.let { HomeState.Hubs(it) } ?: HomeState.Loading)
    val state = mutableState.asStateFlow()

    var watchlist by mutableStateOf<HomeState>(HomeState.Loading)
        private set

    suspend fun loadWatchlist(server: PlexServer) {
        val result = server.watchlistState()
        if (result != HomeState.Error || watchlist !is HomeState.Hubs) watchlist = result
    }

    var returnTo: ShelfPosition? = null
    private var job: Job? = null

    /** Whether the server has answered for every shelf once, or failed to. */
    var listed by mutableStateOf(false)
        private set
    private var pendingRefresh: (suspend () -> Unit)? = null
    private var preparedDetails = false

    /** A new visit can use the latest Plex order. Refreshes on the same visit keep the displayed order. */
    fun beginVisit() {
        latest?.takeIf { it.isNotEmpty() }?.let { mutableState.value = HomeState.Hubs(it) }
    }

    fun load(
        server: PlexServer,
        source: PlexSource? = null,
        save: (PlexServer, HomeSnapshot) -> Unit,
    ) {
        pendingRefresh = { refresh(server, source, save) }
        if (job?.isActive == true) return
        if (mutableState.value !is HomeState.Hubs) mutableState.value = HomeState.Loading
        job =
            viewModelScope.launch {
                while (true) {
                    val next = pendingRefresh ?: break
                    pendingRefresh = null
                    next()
                    listed = true
                }
            }
    }

    private suspend fun refresh(
        server: PlexServer,
        source: PlexSource?,
        save: (PlexServer, HomeSnapshot) -> Unit,
    ) {
        var refreshed: List<Hub> = emptyList()
        val snapshot =
            try {
                server.homeSnapshot(previous) { continuing ->
                    refreshed = playable(listOf(continuing))
                    val updated = refreshed + latest.orEmpty().filterNot { it.id == continuing.id }
                    if (updated.isNotEmpty() || !latest.isNullOrEmpty()) display(updated)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (error: Exception) {
                source?.failed(error)
                if (previous?.usable == false) {
                    latest = refreshed
                    mutableState.value = if (refreshed.isEmpty()) HomeState.Error else HomeState.Hubs(refreshed)
                }
                if (mutableState.value == HomeState.Loading) mutableState.value = HomeState.Error
                return
            }
        previous = snapshot
        display(playable(snapshot.hubs))
        withContext(Dispatchers.IO) { runCatching { save(server, snapshot) } }
        if (!preparedDetails) {
            val first =
                snapshot.hubs
                    .firstOrNull { it.id == "continueWatching" }
                    ?.titles
                    ?.firstOrNull() ?: return
            preparedDetails = true
            viewModelScope.launch(Dispatchers.IO) { runCatching { server.prepareDetails(first) } }
        }
    }

    private fun display(fresh: List<Hub>) {
        latest = fresh
        val rows = fresh.keepingOrder((mutableState.value as? HomeState.Hubs)?.hubs.orEmpty())
        mutableState.value = if (rows.isEmpty()) HomeState.Empty else HomeState.Hubs(rows)
    }
}
