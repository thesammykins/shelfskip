package com.sammykins.player.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.model.Destination
import com.sammykins.player.model.Hub
import com.sammykins.player.model.destination
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun PlexServer.watchlistState(): HomeState =
    withContext(Dispatchers.IO) {
        val titles = runCatching { watchlistTitles() }.getOrNull() ?: return@withContext HomeState.Error
        if (titles.isEmpty()) HomeState.Empty else HomeState.Hubs(listOf(Hub(WATCHLIST, "Watchlist", titles)))
    }

private class WatchlistViewModel : ViewModel() {
    var state by mutableStateOf<HomeState>(HomeState.Loading)
        private set
    var returnTo: ShelfPosition? = null

    suspend fun load(server: PlexServer) {
        if (state !is HomeState.Hubs) state = HomeState.Loading
        state = server.watchlistState()
    }
}

@Composable
fun WatchlistRoute(
    server: PlexServer,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onOpen: (Destination) -> Unit,
) {
    val model = viewModel(key = server.storageId) { WatchlistViewModel() }
    val revision by server.watchlist.changes.collectAsStateWithLifecycle()
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(server, revision, retry) { model.load(server) }
    HomeScreen(
        state = model.state,
        destinations = destinations,
        selected = selected,
        onSelect = onSelect,
        onRetry = { retry++ },
        restore = remember(model) { model.returnTo },
        artwork = { art, width, height -> server.artworkUrl(art, width, height).toString() },
        onOpenTitle = { title, card ->
            title.destination?.let {
                model.returnTo = card
                onOpen(it)
            }
        },
        onResume = { _, _ -> },
        watchlist = true,
        emptyMessage = "No Watchlist titles available on this server.",
    )
}
