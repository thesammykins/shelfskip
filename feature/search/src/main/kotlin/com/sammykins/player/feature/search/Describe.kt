package com.sammykins.player.feature.search

import android.content.Context
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CatalogFrame
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.CatalogQueryField
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PopoverActions
import com.sammykins.player.core.designsystem.PosterGrid
import com.sammykins.player.core.designsystem.holdMenu
import com.sammykins.player.core.designsystem.showsBack
import com.sammykins.player.core.designsystem.showsFocus
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Title
import com.sammykins.player.model.WatchlistId
import com.sammykins.player.plex.PlexShelf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val LONGEST = 200

internal sealed interface DescribeState {
    data object Asking : DescribeState

    /** The viewer turned down every title, so they add a detail. */
    data object Rephrasing : DescribeState

    data object Looking : DescribeState

    data object Failed : DescribeState

    /** At most five, because the viewer picks. Shelfskip never decides which one they meant. */
    data class Found(
        val titles: List<Title>,
    ) : DescribeState
}

/** A title no server here has. */
internal data class Absent(
    val title: Title,
    val saved: Boolean? = null,
)

/** The description lives here until the viewer leaves. It is never saved, logged or put in a report. */
internal class DescribeModel(
    context: Context,
    private val storageId: String,
) : ViewModel() {
    private val store = context.getSharedPreferences("describe", Context.MODE_PRIVATE)

    /** Plex has confirmed that nothing limits this viewer. */
    var allowed by mutableStateOf(false)
        private set
    var open by mutableStateOf(false)
        private set
    var notice by mutableStateOf(false)
        private set
    var text by mutableStateOf("")
        private set
    var state by mutableStateOf<DescribeState>(DescribeState.Asking)
        private set
    var absent by mutableStateOf<Absent?>(null)
        private set
    var returnTo: String? = null
    private var request: Job? = null

    suspend fun check(shelf: PlexShelf) {
        allowed = withContext(Dispatchers.IO) { shelf.mayDescribe() }
        if (!allowed) close()
    }

    /** Starts from what the viewer already typed in Search. */
    fun start(from: String) {
        text = from.trim().take(LONGEST)
        if (store.getBoolean(storageId, false)) open = true else notice = true
    }

    fun answer(agreed: Boolean) {
        notice = false
        if (!agreed) return
        store.edit { putBoolean(storageId, true) }
        open = true
    }

    fun type(value: String) {
        request?.cancel()
        text = value.take(LONGEST)
        if (state != DescribeState.Rephrasing) state = DescribeState.Asking
    }

    fun find(shelf: PlexShelf) {
        val description = text.ifBlank { return }
        request?.cancel()
        returnTo = null
        state = DescribeState.Looking
        request =
            viewModelScope.launch {
                state =
                    try {
                        DescribeState.Found(shelf.describe(description))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("Search", "Can't look up a description: ${e.javaClass.simpleName}")
                        DescribeState.Failed
                    }
            }
    }

    fun reject() {
        state = DescribeState.Rephrasing
    }

    fun ask(title: Title?) {
        absent = title?.let { Absent(it) }
    }

    fun save(shelf: PlexShelf) {
        val title = absent?.title ?: return
        val watchlist =
            shelf.sources
                .firstOrNull { it.active() }
                ?.server
                ?.watchlist ?: return
        viewModelScope.launch {
            val saved =
                withContext(Dispatchers.IO) { runCatching { watchlist.set(WatchlistId(title.id), true) }.isSuccess }
            if (absent?.title == title) absent = Absent(title, saved)
        }
    }

    fun close() {
        request?.cancel()
        open = false
        notice = false
        text = ""
        state = DescribeState.Asking
        absent = null
        returnTo = null
    }
}

@Composable
internal fun DescribeScreen(
    state: DescribeState,
    text: String,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onText: (String) -> Unit,
    onFind: () -> Unit,
    onNone: () -> Unit,
    onClose: () -> Unit,
    restore: String?,
    voice: (() -> Unit)? = null,
    artwork: (Artwork, Int, Int) -> String? = { _, _, _ -> null },
    onOpenTitle: (Title) -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val field = remember { FocusRequester() }
    var editing by remember { mutableStateOf(text.isEmpty()) }
    val titles = (state as? DescribeState.Found)?.titles.orEmpty()
    var bitmap by remember(titles) { mutableStateOf<ImageBitmap?>(null) }
    val find = {
        keyboard?.hide()
        editing = false
        onFind()
    }
    CatalogFrame(destinations, selected, onSelect, bitmap) {
        // Inside the frame, so it comes before the frame's own Back.
        BackHandler(onBack = onClose)
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (showsBack()) {
                    PlayerButton(ButtonAction("Back", onClose, PlayerIcons.Back, iconOnly = true, cue = Cue.Back))
                }
                CatalogQueryField(
                    query = text,
                    onQueryChange = onText,
                    editing = editing,
                    onStartEditing = { editing = true },
                    onDoneEditing = {
                        keyboard?.hide()
                        editing = false
                    },
                    focusRequester = field,
                    prompt = "Describe a film or show",
                    modifier = Modifier.weight(1f, fill = false),
                    onSearch = find,
                )
                if (voice != null) {
                    PlayerButton(ButtonAction("Voice", { voice() }, PlayerIcons.Mic, iconOnly = true))
                }
                PlayerButton(ButtonAction("Find", find, PlayerIcons.Search, iconOnly = true))
            }
            LaunchedEffect(editing) {
                if (editing || titles.isEmpty()) field.requestFocus()
                if (editing) keyboard?.show()
            }
            when (state) {
                DescribeState.Asking -> {}

                DescribeState.Rephrasing -> {
                    CatalogMessage("Add an actor, a decade or where it’s set.")
                }

                DescribeState.Looking -> {
                    Loading(Modifier.padding(top = 16.dp))
                }

                DescribeState.Failed -> {
                    CatalogMessage("Can’t look that up right now.", retry = onFind)
                }

                is DescribeState.Found -> {
                    if (titles.isEmpty()) {
                        CatalogMessage("Nothing fits. Add an actor, a decade or where it’s set.")
                    } else {
                        PosterGrid(
                            items = titles,
                            id = Title::cardId,
                            title = Title::name,
                            subtitle = Title::typeAndYear,
                            poster = { it.poster?.let { art -> artwork(art, 288, 432) } },
                            focus = restore ?: titles.first().cardId.takeIf { showsFocus() },
                            onPoster = { bitmap = it },
                            onOpen = onOpenTitle,
                            onHold = { holdMenu(it) },
                            modifier = Modifier.weight(1f),
                            dimmed = { !it.available },
                        )
                        PlayerButton(
                            ButtonAction("None of these", {
                                onNone()
                                editing = true
                            }),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DescribeNotice(answer: (Boolean) -> Unit) {
    val focus = remember { FocusRequester() }
    DialogPanel("Describe a title") {
        PlayerText(
            "Shelfskip looks up your words on Wikipedia, which also sees your IP address, " +
                "and matches what it finds with Plex. Shelfskip doesn’t keep them.",
        )
        PopoverActions {
            PlayerButton(
                ButtonAction("Back", { answer(false) }, PlayerIcons.Back, cue = Cue.Back),
                Modifier.focusRequester(focus),
            )
            PlayerButton(ButtonAction("Continue", { answer(true) }, PlayerIcons.Check))
        }
        FocusOnOpen(focus)
    }
}

@Composable
internal fun AbsentTitle(
    absent: Absent,
    save: () -> Unit,
    close: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    DialogPanel(absent.title.name) {
        PlayerText(
            when (absent.saved) {
                null -> "This server doesn’t have it."
                true -> "It’s on your Watchlist."
                false -> "Couldn’t add it to your Watchlist."
            },
        )
        PopoverActions {
            PlayerButton(ButtonAction("Back", close, PlayerIcons.Back, cue = Cue.Back), Modifier.focusRequester(focus))
            if (absent.saved != true) {
                PlayerButton(ButtonAction("Add to Watchlist", save, PlayerIcons.BookmarkAdd))
            }
        }
        FocusOnOpen(focus, absent.saved)
    }
}

@Composable
private fun FocusOnOpen(
    focus: FocusRequester,
    key: Any? = null,
) {
    val shows = showsFocus()
    LaunchedEffect(key) { if (shows) focus.requestFocus() }
}
