package com.sammykins.player.feature.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.feature.library.LibraryState.Browse
import com.sammykins.player.feature.library.LibraryState.More
import com.sammykins.player.feature.library.LibraryState.Page
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.model.LibrarySection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class JellyfinLibraryModel(
    private val server: Jellyfin,
) : ViewModel() {
    var state by mutableStateOf<LibraryState>(LibraryState.Loading)
    var restore: String? = null
    private var request: Job? = null

    init {
        refresh()
    }

    fun refresh() {
        val selected = (state as? Browse)?.section?.id
        request?.cancel()
        state = LibraryState.Loading
        request =
            viewModelScope.launch {
                val sections = withContext(Dispatchers.IO) { runCatching { server.libraries() }.getOrNull() }
                when {
                    sections == null -> {
                        state = LibraryState.Error
                    }

                    sections.isEmpty() -> {
                        state = LibraryState.NoLibraries
                    }

                    else -> {
                        val current = sections.find { it.id == selected } ?: sections.first()
                        load(Browse(sections, current, Page.Loading))
                    }
                }
            }
    }

    fun select(section: LibrarySection) {
        val browse = state as? Browse ?: return
        request?.cancel()
        restore = null
        request = viewModelScope.launch { load(browse.copy(section = section, page = Page.Loading)) }
    }

    fun more(last: Int? = null) {
        val browse = state as? Browse ?: return
        val page = browse.page as? Page.Titles ?: return
        val offset =
            when (val more = page.more) {
                is More.Available -> more.offset
                is More.Error -> if (last == null) more.offset else return
                else -> return
            }
        if (last == null || last >= page.items.size - 16) request = viewModelScope.launch { load(browse, offset) }
    }

    private suspend fun load(
        browse: Browse,
        start: Int = 0,
    ) {
        val previous = browse.page as? Page.Titles
        state = browse.copy(page = previous?.copy(more = More.Loading(start)) ?: Page.Loading)
        val result = withContext(Dispatchers.IO) { runCatching { server.browse(browse.section, start) }.getOrNull() }
        val page =
            when {
                result == null -> {
                    previous?.copy(more = More.Error(start)) ?: Page.Error
                }

                previous == null && result.titles.isEmpty() -> {
                    Page.Empty
                }

                else -> {
                    Page.Titles(
                        (previous?.items.orEmpty() + result.titles).distinctBy { it.id },
                        result.nextIndex?.let { More.Available(it) } ?: More.End,
                    )
                }
            }
        state = browse.copy(page = page)
    }
}

@Composable
fun JellyfinLibrary(
    server: Jellyfin,
    destinations: List<NavDestination>,
    onSelect: (Int) -> Unit,
    open: (String) -> Unit,
) {
    val model = viewModel { JellyfinLibraryModel(server) }
    LibraryScreen(
        model.state,
        destinations,
        1,
        onSelect,
        model::select,
        { last, _ -> model.more(last) },
        { model.more() },
        model::refresh,
        model.restore,
        { art, w, h -> server.artworkUrl(art, w, h).toString() },
        refresh = ButtonAction("Refresh library", model::refresh, PlayerIcons.Refresh, iconOnly = true),
        onApply = null,
        onHold = null,
    ) {
        model.restore = it.id
        open(it.id)
    }
}
