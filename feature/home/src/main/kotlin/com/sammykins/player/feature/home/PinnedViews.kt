package com.sammykins.player.feature.home

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinError
import com.sammykins.player.jellyfin.LibraryListing
import com.sammykins.player.jellyfin.browseSections
import com.sammykins.player.model.Hub
import com.sammykins.player.model.LibraryView
import com.sammykins.player.plex.PlexHttpException
import com.sammykins.player.plex.PlexShelf
import com.sammykins.player.plex.PlexSignInRequired
import com.sammykins.player.plex.ShelfLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import com.sammykins.player.plex.ShelfPage as LibraryTitles

private const val SHOWN = 20

/** Titles in [view], or none once this viewer can't open its library. [owner] is the server it was pinned under. */
internal fun PlexShelf.titles(
    view: LibraryView,
    owner: String,
): ReadShelf {
    val id = view.section.from(owner).id
    val library = ShelfLibrary(this)
    var read: LibraryTitles? = null
    return { start ->
        withContext(Dispatchers.IO) {
            library.browseSections()
            val section = library.section(id)
            if (section == null) {
                emptyList<Nothing>() to null
            } else {
                library.libraryPage(section, read.takeIf { start > 0 }, view.query).let {
                    read = it
                    it.titles to it.nextOffset
                }
            }
        }
    }
}

internal fun Jellyfin.titles(view: LibraryView): ReadShelf =
    { start ->
        withContext(Dispatchers.IO) {
            val section = browseSections().find { it.id == view.section.id }
            if (section == null) {
                emptyList<Nothing>() to null
            } else {
                LibraryListing(this@titles, section, view.query).page(start).let { it.titles to it.nextIndex }
            }
        }
    }

internal fun Exception.outage(): Boolean {
    val status =
        when (this) {
            is PlexHttpException -> status
            is JellyfinError -> status
            else -> return this is IOException && this !is PlexSignInRequired
        }
    return status in 500..599 || status == 408
}

/** Shelves for the views a viewer pinned, by [LibraryView.id]. Each keeps its titles until its library answers again. */
internal class PinnedModel : ViewModel() {
    var hubs by mutableStateOf(emptyMap<String, Hub>())
        private set

    suspend fun refresh(
        views: List<LibraryView>,
        read: (LibraryView) -> ReadShelf,
    ) {
        hubs = hubs.filterKeys { id -> views.any { it.id == id } }
        for (view in views) {
            try {
                val (titles, next) = read(view)(0)
                val more = next != null || titles.size > SHOWN
                hubs += view.id to Hub(view.id, view.section.name, titles.take(SHOWN), view.label, more)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Home", "Can't read a pinned view: ${e.javaClass.simpleName}")
                // An outage keeps the last titles. A refusal must not show what the viewer may no longer see.
                if (!e.outage()) hubs -= view.id
            }
        }
    }
}

/** After what the viewer is in the middle of, until they move them. */
internal fun List<Hub>.withPinned(pinned: List<Hub>): List<Hub> =
    toMutableList().apply { addAll(indexOfLast { it.id == CONTINUE_WATCHING || it.id == NEXT_UP } + 1, pinned) }

internal fun HomeState.withPinned(pinned: List<Hub>): HomeState =
    when {
        pinned.isEmpty() -> this
        this is HomeState.Hubs -> HomeState.Hubs(hubs.withPinned(pinned))
        this == HomeState.Empty -> HomeState.Hubs(pinned)
        else -> this
    }

/** Reads the pinned views on every visit, once [ready], and again when the app comes back or [revision] changes. */
@Composable
internal fun pinnedShelves(
    storageId: String,
    source: Any?,
    layout: HomeLayout,
    ready: Boolean,
    revision: Any?,
    read: (LibraryView) -> ReadShelf,
): List<Hub> {
    val model = viewModel(key = "$storageId/pinned") { PinnedModel() }
    val views = layout.views.filter { layout.shelf(it.id).visible }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val reader by rememberUpdatedState(read)
    LaunchedEffect(model, source, views, ready, revision, lifecycle) {
        if (ready) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { model.refresh(views) { reader(it) } }
    }
    return views.mapNotNull { view -> model.hubs[view.id]?.takeIf { it.titles.isNotEmpty() } }
}
