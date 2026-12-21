package com.sammykins.player.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinError
import com.sammykins.player.model.Hub
import com.sammykins.player.model.Title
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

private class JellyfinHomeModel : ViewModel() {
    var state by mutableStateOf<HomeState>(HomeState.Loading)
    var returnTo: ShelfPosition? = null

    suspend fun refresh(server: Jellyfin) {
        repeat(2) { attempt ->
            if (attempt > 0) delay(15_000)
            val previous = (state as? HomeState.Hubs)?.hubs.orEmpty()
            val (next, retry) = withContext(Dispatchers.IO) { server.loadHome(previous) }
            state = next
            if (!retry) return
        }
    }
}

private fun Jellyfin.loadHome(previous: List<Hub>): Pair<HomeState, Boolean> {
    var failed = false
    var retry = false

    fun read(
        fallback: () -> List<Hub>,
        fetch: () -> List<Hub>,
    ): List<Hub> =
        try {
            fetch()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
            // An empty response or withdrawn access must never revive an old shelf.
            if (e is IOException && (e !is JellyfinError || e.status in 500..599 || e.status == 408)) {
                retry = true
                fallback()
            } else {
                emptyList()
            }
        }

    val resume =
        read({ previous.filter { it.id == CONTINUE_WATCHING } }) {
            listOf(Hub(CONTINUE_WATCHING, "Continue Watching", resume()))
        }
    val sections =
        read({ previous.filterNot { it.id == CONTINUE_WATCHING } }) {
            libraries().flatMap { library ->
                read({ previous.filter { it.id == library.id } }) {
                    listOf(Hub(library.id, library.name, browse(library).titles.take(20)))
                }
            }
        }
    val hubs = (resume + sections).filter { it.titles.isNotEmpty() }
    val state =
        when {
            hubs.isNotEmpty() -> HomeState.Hubs(hubs)
            failed -> HomeState.Error
            else -> HomeState.Empty
        }
    return state to retry
}

@Composable
fun JellyfinHome(
    server: Jellyfin,
    destinations: List<NavDestination>,
    onSelect: (Int) -> Unit,
    onOpen: (String) -> Unit,
    preferences: HomePreferences,
    playbackRevision: Int,
    onResume: (Title) -> Unit,
) {
    val model = viewModel(key = server.storageId) { JellyfinHomeModel() }
    var retry by remember { mutableStateOf(false) }
    LaunchedEffect(server, retry, playbackRevision) { model.refresh(server) }
    val state = model.state
    val layout = preferences.layout
    LaunchedEffect(preferences, state) {
        if (state is HomeState.Hubs) preferences.discover(state.hubs)
    }
    val display =
        remember(state, layout) {
            if (state !is HomeState.Hubs) return@remember state
            val visible =
                layout.display(state.hubs).map { hub ->
                    // A series poster can carry lettering that the wide hero crops behind Resume.
                    if (hub.id == CONTINUE_WATCHING && layout.shelf(hub.id).wide) {
                        hub.copy(titles = hub.titles.map { it.copy(poster = null) })
                    } else {
                        hub
                    }
                }
            if (visible.isEmpty()) HomeState.Empty else HomeState.Hubs(visible)
        }
    HomeScreen(
        display,
        destinations,
        0,
        onSelect,
        { retry = !retry },
        model.returnTo,
        { art, w, h -> server.artworkUrl(art, w, h).toString() },
        { title, card ->
            model.returnTo = card
            onOpen(title.id)
        },
        { title, card ->
            model.returnTo = card
            onResume(title)
        },
        provider = "Jellyfin",
        layout = layout,
        emptyMessage = "Choose Home shelves in More → Settings → Appearance.".takeIf { state is HomeState.Hubs },
    )
}
