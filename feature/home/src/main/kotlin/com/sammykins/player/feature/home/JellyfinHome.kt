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
                runCatching {
                    val hubs =
                        buildList {
                            val resume = server.resume()
                            if (resume.isNotEmpty()) add(Hub(CONTINUE_WATCHING, "Continue Watching", resume))
                            for (library in server.libraries()) {
                                val titles = server.browse(library).titles.take(20)
                                if (titles.isNotEmpty()) add(Hub(library.id, library.name, titles))
                            }
                        }
                    if (hubs.isEmpty()) HomeState.Empty else HomeState.Hubs(hubs)
                }.getOrDefault(HomeState.Error)
            }
    }
}

@Composable
fun JellyfinHome(
    server: Jellyfin,
    destinations: List<NavDestination>,
    onSelect: (Int) -> Unit,
    onOpen: (String) -> Unit,
    onResume: (Title) -> Unit,
) {
    val model = viewModel { JellyfinHomeModel() }
    var retry by remember { mutableStateOf(false) }
    LaunchedEffect(retry) { model.refresh(server) }
    HomeScreen(
        model.state,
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
    )
}
