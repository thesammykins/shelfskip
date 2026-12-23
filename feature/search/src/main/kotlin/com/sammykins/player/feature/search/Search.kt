package com.sammykins.player.feature.search

import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CatalogFrame
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.CatalogQueryField
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PosterGrid
import com.sammykins.player.core.designsystem.ServerFilter
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.plex.PlexShelf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SearchPage(
    val titles: List<Title>,
    val nextIndex: Int? = null,
)

internal sealed interface SearchState {
    val query: String

    data object Prompt : SearchState {
        override val query = ""
    }

    data class Loading(
        override val query: String,
    ) : SearchState

    data class Empty(
        override val query: String,
    ) : SearchState

    data class Error(
        override val query: String,
    ) : SearchState

    data class Results(
        override val query: String,
        val titles: List<Title>,
        val nextIndex: Int? = null,
        val retryPage: Boolean = false,
    ) : SearchState
}

private class SearchViewModel(
    private val find: (suspend (String, Int) -> SearchPage)? = null,
) : ViewModel() {
    private val mutableState = MutableStateFlow<SearchState>(SearchState.Prompt)
    val state = mutableState.asStateFlow()
    var returnTo: String? = null
    private var request: Job? = null
    private var shelf: PlexShelf? = null

    fun select(next: PlexShelf) {
        if (shelf?.sources == next.sources) return
        shelf = next
        retry()
    }

    fun query(value: String) = search(value, wait = true)

    fun retry() = search(mutableState.value.query, wait = false)

    fun more() {
        val find = find ?: return
        val results = state.value as? SearchState.Results ?: return
        val offset = results.nextIndex ?: return
        if (request?.isActive == true) return
        request =
            viewModelScope.launch {
                val page = withContext(Dispatchers.IO) { runCatching { find(results.query, offset) }.getOrNull() }
                mutableState.value =
                    if (page == null) {
                        results.copy(retryPage = true)
                    } else {
                        val titles = (results.titles + page.titles).distinctBy { it.id }
                        SearchState.Results(results.query, titles, page.nextIndex)
                    }
            }
    }

    private fun search(
        query: String,
        wait: Boolean,
    ) {
        request?.cancel()
        returnTo = null
        if (query.isEmpty()) {
            mutableState.value = SearchState.Prompt
        } else if (query.isBlank()) {
            mutableState.value = SearchState.Empty(query)
        } else {
            mutableState.value = SearchState.Loading(query)
            request =
                viewModelScope.launch {
                    if (wait) delay(300)
                    val selection = shelf
                    if (selection != null) {
                        try {
                            selection.search(query).collect { titles ->
                                mutableState.value =
                                    if (titles.isEmpty()) {
                                        SearchState.Empty(
                                            query,
                                        )
                                    } else {
                                        SearchState.Results(query, titles)
                                    }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            mutableState.value = SearchState.Error(query)
                        }
                        return@launch
                    }
                    val page = withContext(Dispatchers.IO) { runCatching { checkNotNull(find)(query, 0) } }.getOrNull()
                    mutableState.value =
                        when {
                            page == null -> SearchState.Error(query)
                            page.titles.isEmpty() -> SearchState.Empty(query)
                            else -> SearchState.Results(query, page.titles.distinctBy { it.id }, page.nextIndex)
                        }
                }
        }
    }
}

@Composable
fun SearchRoute(
    server: PlexServer,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onOpenTitle: (String) -> Unit,
) = SearchRoute(
    "Plex",
    { query, _ -> SearchPage(server.search(query)) },
    { art, w, h -> server.artworkUrl(art, w, h).toString() },
    destinations,
    selected,
    onSelect,
) { onOpenTitle(it.id) }

@Composable
fun SearchRoute(
    provider: String,
    find: suspend (String, Int) -> SearchPage,
    artwork: (Artwork, Int, Int) -> String?,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onOpenTitle: (Title) -> Unit,
) {
    val model = viewModel { SearchViewModel(find) }
    SearchContent(model, provider, artwork, destinations, selected, onSelect, onOpenTitle = onOpenTitle)
}

@Composable
fun SearchRoute(
    shelf: PlexShelf,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    servers: ServerFilter?,
    onOpenTitle: (PlexServer, Title) -> Unit,
) {
    val model = viewModel { SearchViewModel() }
    LaunchedEffect(shelf.sources) { model.select(shelf) }
    SearchContent(model, "Plex", shelf::artwork, destinations, selected, onSelect, servers) { title ->
        shelf.server(title.source?.storageId)?.let { onOpenTitle(it, title) }
    }
}

@Composable
private fun SearchContent(
    model: SearchViewModel,
    provider: String,
    artwork: (Artwork, Int, Int) -> String?,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    servers: ServerFilter? = null,
    onOpenTitle: (Title) -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val restore = remember { model.returnTo }
    var editing by remember { mutableStateOf(false) }
    // Voice search hands the query to the system recogniser, the Google TV remote's Assistant mic.
    val speech =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let {
                    editing = false
                    model.query(it)
                }
        }
    val context = LocalContext.current
    val voice =
        remember {
            val intent =
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "Search $provider library")
            if (intent.resolveActivity(context.packageManager) != null) {
                {
                    runCatching { speech.launch(intent) }
                    Unit
                }
            } else {
                null
            }
        }
    SearchScreen(
        state,
        destinations,
        selected,
        onSelect,
        editing,
        { editing = it },
        model::query,
        model::retry,
        restore,
        voice = voice,
        artwork = artwork,
        provider = provider,
        onMore = model::more,
        servers = servers,
    ) { title ->
        model.returnTo = title.cardId
        onOpenTitle(title)
    }
}

@Composable
internal fun SearchScreen(
    state: SearchState,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    editing: Boolean,
    onEditing: (Boolean) -> Unit,
    onQuery: (String) -> Unit,
    onRetry: () -> Unit,
    restore: String?,
    voice: (() -> Unit)? = null,
    artwork: (Artwork, Int, Int) -> String? = { _, _, _ -> null },
    provider: String = "Plex",
    onMore: () -> Unit = {},
    servers: ServerFilter? = null,
    onOpenTitle: (Title) -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val queryField = remember { FocusRequester() }
    val titles = (state as? SearchState.Results)?.titles.orEmpty()
    val restoreId = remember { restore?.takeIf { id -> titles.any { it.cardId == id } } }
    val firstQuery = remember { state.query }
    var returning by remember { mutableStateOf(restoreId != null) }
    var recent by remember { mutableStateOf(emptyList<String>()) }
    var bitmap by remember(titles) { mutableStateOf<ImageBitmap?>(null) }
    CatalogFrame(
        destinations,
        selected,
        onSelect,
        bitmap,
        servers = servers,
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                CatalogQueryField(
                    query = state.query,
                    provider = provider,
                    onQueryChange = onQuery,
                    editing = editing,
                    onStartEditing = { onEditing(true) },
                    onDoneEditing = {
                        keyboard?.hide()
                        onEditing(false)
                    },
                    focusRequester = queryField,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (voice != null) {
                    PlayerButton(ButtonAction("Voice search", { voice() }, PlayerIcons.Mic, iconOnly = true))
                }
                if (state.query.isNotEmpty()) {
                    val isTouch = touch()
                    PlayerButton(
                        ButtonAction(
                            "Clear search",
                            onClick = {
                                if (state is SearchState.Results) {
                                    recent = (listOf(state.query.trim()) + recent).distinct().take(3)
                                }
                                onQuery("")
                                if (isTouch && !editing) onEditing(true) else queryField.requestFocus()
                            },
                            icon = PlayerIcons.ClosePlayer,
                            iconOnly = true,
                        ),
                    )
                }
            }
            LaunchedEffect(editing) {
                if (editing || !returning) queryField.requestFocus()
                returning = false
                if (editing) keyboard?.show()
            }
            when (state) {
                SearchState.Prompt -> {
                    if (recent.isNotEmpty()) {
                        PlayerText("Recent searches", style = PlayerTheme.type.shelf)
                        recent.forEach { query ->
                            PlayerButton(ButtonAction(query, { onQuery(query) }, PlayerIcons.Clock))
                        }
                    }
                }

                is SearchState.Loading -> {
                    Loading(Modifier.padding(top = 16.dp))
                }

                is SearchState.Empty -> {
                    CatalogMessage("No matches found.")
                }

                is SearchState.Error -> {
                    CatalogMessage("Can’t reach $provider.", retry = onRetry)
                }

                is SearchState.Results -> {
                    val count = if (titles.size == 1) "1 result" else "${titles.size} results"
                    if (state.retryPage) {
                        PlayerButton(ButtonAction("Retry loading more results", onMore))
                    } else {
                        val label = if (state.nextIndex == null) count else "${titles.size}+ results"
                        PlayerText(label, style = PlayerTheme.type.shelf)
                    }
                    PosterGrid(
                        items = titles,
                        onNearEnd = onMore.takeIf { state.nextIndex != null && !state.retryPage },
                        id = Title::cardId,
                        title = Title::name,
                        subtitle = { title ->
                            title
                                .caption(
                                    when (val kind = title.kind) {
                                        is TitleKind.Movie -> {
                                            listOfNotNull(
                                                "Movie".takeIf { title.source == null },
                                                kind.year,
                                            ).joinToString(" · ")
                                        }

                                        is TitleKind.Show -> {
                                            listOfNotNull(
                                                "TV show".takeIf { title.source == null },
                                                kind.year,
                                            ).joinToString(" · ")
                                        }

                                        is TitleKind.Episode -> {
                                            kind.show.ifBlank { "Episode" }
                                        }

                                        else -> {
                                            null
                                        }
                                    },
                                ).ifEmpty { null }
                        },
                        poster = { it.poster?.let { art -> artwork(art, 288, 432) } },
                        focus = restoreId.takeIf { firstQuery == state.query },
                        onPoster = { bitmap = it },
                        onOpen = {
                            keyboard?.hide()
                            onEditing(false)
                            onOpenTitle(it)
                        },
                    )
                }
            }
        }
    }
}
