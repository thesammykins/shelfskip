package com.sammykins.player.feature.search

import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.focus.onFocusChanged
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
import com.sammykins.player.core.designsystem.CatalogPoster
import com.sammykins.player.core.designsystem.CatalogQueryField
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.rememberPosterSeed
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    ) : SearchState
}

private class SearchViewModel(
    private val server: PlexServer,
) : ViewModel() {
    private val mutableState = MutableStateFlow<SearchState>(SearchState.Prompt)
    val state = mutableState.asStateFlow()
    var returnTo: String? = null
    private var request: Job? = null

    fun query(value: String) = search(value, wait = true)

    fun retry() = search(mutableState.value.query, wait = false)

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
                    val titles = withContext(Dispatchers.IO) { runCatching { server.search(query) } }.getOrNull()
                    mutableState.value =
                        when {
                            titles == null -> SearchState.Error(query)
                            titles.isEmpty() -> SearchState.Empty(query)
                            else -> SearchState.Results(query, titles)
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
) {
    val model = viewModel { SearchViewModel(server) }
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
                    .putExtra(RecognizerIntent.EXTRA_PROMPT, "Search Plex library")
            if (intent.resolveActivity(context.packageManager) != null) {
                {
                    runCatching { speech.launch(intent) }
                    Unit
                }
            } else {
                null
            }
        }
    SearchScreen(state, destinations, selected, onSelect, editing, {
        editing = it
    }, model::query, model::retry, restore, voice = voice, artwork = { art, width, height ->
        server.artworkUrl(art, width, height).toString()
    }) { id ->
        model.returnTo = id
        onOpenTitle(id)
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
    onOpenTitle: (String) -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val queryField = remember { FocusRequester() }
    val titles = (state as? SearchState.Results)?.titles.orEmpty()
    val restoreId = restore?.takeIf { id -> titles.any { it.id == id } }
    var restored by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf<Title?>(null) }
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    val active = focused?.takeIf { it in titles }
    CatalogFrame(
        destinations,
        selected,
        onSelect,
        active?.backdrop?.let { artwork(it, 1280, 720) },
        rememberPosterSeed(
            bitmap.takeIf {
                active !=
                    null
            },
        ),
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PlayerText("Search", style = PlayerTheme.type.headline)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                CatalogQueryField(
                    query = state.query,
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
                    PlayerButton(
                        ButtonAction("Clear", onClick = {
                            onQuery("")
                            queryField.requestFocus()
                        }),
                    )
                }
            }
            LaunchedEffect(editing) {
                if (editing || restoreId == null || restored) queryField.requestFocus()
                if (editing) keyboard?.show()
            }
            when (state) {
                SearchState.Prompt -> {
                    CatalogMessage("Enter a title to search.")
                }

                is SearchState.Loading -> {
                    Loading(Modifier.padding(top = 16.dp))
                }

                is SearchState.Empty -> {
                    CatalogMessage("No matches found.")
                }

                is SearchState.Error -> {
                    CatalogMessage("Can’t reach Plex.", retry = onRetry)
                }

                is SearchState.Results -> {
                    val groups =
                        state.titles
                            .groupBy {
                                when (it.kind) {
                                    is TitleKind.Movie -> "Movies"
                                    is TitleKind.Show -> "TV shows"
                                    is TitleKind.Episode -> "Episodes"
                                    else -> "Other"
                                }
                            }.entries
                            .sortedBy { listOf("Movies", "TV shows", "Episodes", "Other").indexOf(it.key) }
                    val groupIndex =
                        groups
                            .indexOfFirst { group ->
                                group.value.any { it.id == restoreId }
                            }.coerceAtLeast(0)
                    val results = rememberLazyListState(initialFirstVisibleItemIndex = groupIndex)
                    val previous = remember { FocusRequester() }
                    LazyColumn(
                        modifier = Modifier.frostedEdges(results, vertical = true),
                        state = results,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(groups, key = { it.key }) { (kind, items) ->
                            val itemIndex = items.indexOfFirst { it.id == restoreId }.coerceAtLeast(0)
                            val posters = rememberLazyListState(initialFirstVisibleItemIndex = itemIndex)
                            Column {
                                PlayerText(
                                    kind,
                                    style = PlayerTheme.type.title,
                                )
                                LazyRow(
                                    modifier = Modifier.frostedEdges(posters),
                                    state = posters,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 14.dp),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                ) {
                                    items(items, key = { it.id }) { item ->
                                        var image by remember { mutableStateOf<ImageBitmap?>(null) }
                                        CatalogPoster(
                                            title = item.name,
                                            subtitle =
                                                when (val type = item.kind) {
                                                    is TitleKind.Movie -> type.year?.toString()
                                                    is TitleKind.Show -> type.year?.toString()
                                                    is TitleKind.Episode -> type.show.takeIf { it.isNotBlank() }
                                                    else -> null
                                                },
                                            url = item.poster?.let { artwork(it, 288, 432) },
                                            onClick = {
                                                keyboard?.hide()
                                                onEditing(false)
                                                onOpenTitle(item.id)
                                            },
                                            modifier = Modifier.width(112.dp),
                                            focusModifier =
                                                (
                                                    if (item.id ==
                                                        restoreId
                                                    ) {
                                                        Modifier.focusRequester(previous)
                                                    } else {
                                                        Modifier
                                                    }
                                                ).onFocusChanged {
                                                    if (it.isFocused) {
                                                        focused = item
                                                        bitmap = image
                                                    }
                                                },
                                            onImage = {
                                                image = it
                                                if (focused == item) bitmap = it
                                            },
                                        )
                                        if (item.id == restoreId) {
                                            LaunchedEffect(Unit) { if (!restored) restored = previous.requestFocus() }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
