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
import com.sammykins.player.model.Hub
import com.sammykins.player.model.Title
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class JellyfinHomeModel : ViewModel() {
    var state by mutableStateOf<HomeState>(HomeState.Loading)
    var returnTo: ShelfPosition? = null

    suspend fun refresh(server: Jellyfin) {
        state =
            withContext(Dispatchers.IO) {
                val resume = runCatching { server.resume() }.getOrNull()
                val libraries = runCatching { server.libraries() }.getOrNull()
                var failed = resume == null || libraries == null
                val hubs =
                    buildList {
                        if (!resume.isNullOrEmpty()) add(Hub(CONTINUE_WATCHING, "Continue Watching", resume))
                        for (library in libraries.orEmpty()) {
                            val titles = runCatching { server.browse(library).titles.take(20) }.getOrNull()
                            if (titles == null) failed = true
                            if (!titles.isNullOrEmpty()) add(Hub(library.id, library.name, titles))
                        }
                    }
                when {
                    hubs.isNotEmpty() -> HomeState.Hubs(hubs)
                    failed -> HomeState.Error
                    else -> HomeState.Empty
                }
            }
    }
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
    val model = viewModel { JellyfinHomeModel() }
    var retry by remember { mutableStateOf(false) }
    LaunchedEffect(retry, playbackRevision) { model.refresh(server) }
    val state = model.state
    val layout = preferences.layout
    LaunchedEffect(preferences, state) {
        if (state is HomeState.Hubs) preferences.discover(state.hubs)
    }
    val display =
        remember(state, layout) {
            if (state !is HomeState.Hubs) return@remember state
            val visible = layout.display(state.hubs)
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
