package com.sammykins.player.feature.home

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sammykins.player.model.Hub
import com.sammykins.player.model.destination
import com.sammykins.player.plex.HomeSnapshot
import com.sammykins.player.plex.PlexServer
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

private fun <T, K> List<T>.inDisplayedOrder(
    shown: List<T>,
    key: (T) -> K,
): List<T> {
    val remaining = associateByTo(LinkedHashMap(), key)
    return shown.mapNotNull { remaining.remove(key(it)) } + remaining.values
}

internal class HomeViewModel(
    cached: HomeSnapshot?,
) : ViewModel() {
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

    /** The title Details was opened from, so focus returns to it. */
    var returnTo: String? = null
    private var job: Job? = null

    /** A new visit can use the latest Plex order. Refreshes on the same visit keep the displayed order. */
    fun beginVisit() {
        latest?.takeIf { it.isNotEmpty() }?.let { mutableState.value = HomeState.Hubs(it) }
    }

    fun load(
        server: PlexServer,
        save: (PlexServer, HomeSnapshot) -> Unit,
    ) {
        if (job?.isActive == true) return
        if (mutableState.value !is HomeState.Hubs) mutableState.value = HomeState.Loading
        job =
            viewModelScope.launch {
                val snapshot =
                    try {
                        server.homeSnapshot { continuing ->
                            if (mutableState.value !is HomeState.Hubs) {
                                playable(listOf(continuing)).takeIf { it.isNotEmpty() }?.let {
                                    mutableState.value = HomeState.Hubs(it)
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (mutableState.value !is HomeState.Hubs) mutableState.value = HomeState.Error
                        return@launch
                    }
                val fresh = playable(snapshot.hubs)
                latest = fresh
                val shown = (mutableState.value as? HomeState.Hubs)?.hubs.orEmpty()
                val old = shown.associateBy { it.id }
                val rows =
                    fresh.inDisplayedOrder(shown, Hub::id).map { hub ->
                        hub.copy(titles = hub.titles.inDisplayedOrder(old[hub.id]?.titles.orEmpty()) { it.id })
                    }
                mutableState.value = if (rows.isEmpty()) HomeState.Empty else HomeState.Hubs(rows)
                withContext(Dispatchers.IO) { runCatching { save(server, snapshot) } }
            }
    }
}
