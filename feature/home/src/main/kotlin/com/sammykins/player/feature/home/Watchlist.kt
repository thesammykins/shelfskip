package com.sammykins.player.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PopoverActions
import com.sammykins.player.core.designsystem.showsFocus
import com.sammykins.player.model.Destination
import com.sammykins.player.model.Hub
import com.sammykins.player.model.Title
import com.sammykins.player.model.WatchlistId
import com.sammykins.player.model.destination
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal suspend fun PlexServer.watchlistState(missing: Boolean = false): HomeState =
    withContext(Dispatchers.IO) {
        val titles = runCatching { watchlistTitles(missing) }.getOrNull() ?: return@withContext HomeState.Error
        if (titles.isEmpty()) HomeState.Empty else HomeState.Hubs(listOf(Hub(WATCHLIST, "Watchlist", titles)))
    }

private class WatchlistViewModel : ViewModel() {
    var state by mutableStateOf<HomeState>(HomeState.Loading)
        private set
    var returnTo: ShelfPosition? = null

    suspend fun load(server: PlexServer) {
        if (state !is HomeState.Hubs) state = HomeState.Loading
        state = server.watchlistState(missing = true)
    }

    /** A title this server doesn't have, whose only choice is to leave the list. */
    var asking by mutableStateOf<Title?>(null)
        private set
    var failed by mutableStateOf(false)
        private set

    fun ask(title: Title?) {
        failed = false
        asking = title
    }

    suspend fun remove(server: PlexServer) {
        val title = asking ?: return
        val removed =
            withContext(Dispatchers.IO) { runCatching { server.watchlist.set(WatchlistId(title.id), false) }.isSuccess }
        if (removed) ask(null) else failed = true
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
    val scope = rememberCoroutineScope()
    model.asking?.let { title ->
        PlayerDialog({ model.ask(null) }) {
            Unavailable(title, model.failed, { scope.launch { model.remove(server) } }) { model.ask(null) }
        }
    }
    HomeScreen(
        state = model.state,
        destinations = destinations,
        selected = selected,
        onSelect = onSelect,
        onRetry = { retry++ },
        restore = remember(model) { model.returnTo },
        artwork = { art, width, height -> server.artworkUrl(art, width, height).toString() },
        onOpenTitle = { title, card ->
            if (!title.available) model.ask(title)
            title.destination?.let {
                model.returnTo = card
                onOpen(it)
            }
        },
        onResume = { _, _ -> },
        grid = true,
        emptyMessage = "No Watchlist titles available on this server.",
    )
}

@Composable
internal fun Unavailable(
    title: Title,
    failed: Boolean,
    remove: () -> Unit,
    close: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    DialogPanel(title.name) {
        PlayerText(if (failed) "Couldn’t remove it from your Watchlist" else "This server doesn’t have it.")
        PopoverActions {
            val action = ButtonAction("Remove from Watchlist", remove, PlayerIcons.Bookmark)
            PlayerButton(ButtonAction("Back", close, PlayerIcons.Back, cue = Cue.Back), Modifier.focusRequester(focus))
            PlayerButton(action)
        }
        val focusOnOpen = showsFocus()
        LaunchedEffect(Unit) { if (focusOnOpen) focus.requestFocus() }
    }
}
