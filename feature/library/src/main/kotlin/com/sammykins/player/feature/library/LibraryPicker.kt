package com.sammykins.player.feature.library

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.ChoiceMenu
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.MenuPanel
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.browseSections
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.LibraryView
import com.sammykins.player.plex.PlexShelf
import com.sammykins.player.plex.ShelfLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/** The views on Home and the libraries on the menu, which belong to another feature. */
class LibraryPins(
    val isOnHome: (LibraryView) -> Boolean,
    val toggle: (LibraryView) -> Unit,
    val isOnMenu: (LibrarySection) -> Boolean,
    val toggleMenu: (LibrarySection) -> Unit,
)

/** Library opens on this one next, as if the viewer had picked it there. */
fun Context.openLibraryOn(
    shelf: PlexShelf,
    id: String,
) = libraryPreferences(shelf).edit { putString("lastSection", id) }

fun Context.openLibraryOn(
    server: Jellyfin,
    id: String,
) = libraryPreferences(server).edit { putString("lastSection", id) }

internal fun Context.libraryPreferences(shelf: PlexShelf): SharedPreferences {
    // Keep existing single-server preferences. A list of machine IDs can exceed the filename limit.
    val ids = shelf.members
    val id = ids.singleOrNull() ?: "all:${UUID.nameUUIDFromBytes(ids.joinToString(":").toByteArray())}"
    return getSharedPreferences("library-$id", Context.MODE_PRIVATE)
}

/** Every library, from a page outside Library. [open] shows Library, on the one the viewer picked. */
@Composable
fun LibraryPicker(
    shelf: PlexShelf,
    close: () -> Unit,
    open: () -> Unit,
) {
    val preferences = LocalContext.current.applicationContext.libraryPreferences(shelf)
    LibraryPicker(preferences, { ShelfLibrary(shelf).browseSections() }, close, open)
}

@Composable
fun LibraryPicker(
    server: Jellyfin,
    close: () -> Unit,
    open: () -> Unit,
) {
    val preferences = LocalContext.current.applicationContext.libraryPreferences(server)
    LibraryPicker(preferences, server::browseSections, close, open)
}

@Composable
private fun LibraryPicker(
    preferences: SharedPreferences,
    read: suspend () -> List<LibrarySection>,
    close: () -> Unit,
    open: () -> Unit,
) = PlayerDialog(close) {
    var attempt by remember { mutableIntStateOf(0) }
    val load by rememberUpdatedState(read)
    key(attempt) {
        val result by produceState<Result<List<LibrarySection>>?>(null) {
            value = withContext(Dispatchers.IO) { runCatching { load() } }
        }
        val sections = result?.getOrNull()
        if (sections.isNullOrEmpty()) {
            MenuPanel("Libraries") {
                if (result == null) {
                    Loading()
                } else {
                    CatalogMessage("Can’t reach the server.", retry = { attempt++ })
                }
            }
        } else {
            val last = preferences.all["lastSection"]
            ChoiceMenu("Libraries", sections, sections.find { it.id == last } ?: sections.first(), { it.name }) {
                preferences.edit { putString("lastSection", it.id) }
                open()
            }
        }
    }
}
