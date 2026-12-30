package com.sammykins.player.feature.search

import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.focus.focusRestorer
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
import com.sammykins.player.core.designsystem.CatalogLoading
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.CatalogQueryField
import com.sammykins.player.core.designsystem.CatalogStatus
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.FilterChip
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PosterGrid
import com.sammykins.player.core.designsystem.ServerFilter
import com.sammykins.player.core.designsystem.bleed
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.holdMenu
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.SearchGroup
import com.sammykins.player.model.SearchResults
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
        val groups: List<SearchGroup> = emptyList(),
    ) : SearchState
}

private class SearchViewModel(
    private val find: (suspend (String, Int) -> SearchResults)? = null,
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
                        results.copy(titles = titles, nextIndex = page.nextIndex, retryPage = false)
                    }
            }
    }

    private fun found(
        query: String,
        page: SearchResults,
    ) = if (page.titles.isEmpty() && page.groups.isEmpty()) {
        SearchState.Empty(query)
    } else {
        SearchState.Results(query, page.titles.distinctBy { it.cardId }, page.nextIndex, groups = page.groups)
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
                            selection.search(query).collect { mutableState.value = found(query, it) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            mutableState.value = SearchState.Error(query)
                        }
                        return@launch
                    }
                    val page = withContext(Dispatchers.IO) { runCatching { checkNotNull(find)(query, 0) } }.getOrNull()
                    mutableState.value = page?.let { found(query, it) } ?: SearchState.Error(query)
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
    onOpenGroup: (SearchGroup) -> Unit,
    onOpenTitle: (String) -> Unit,
) = SearchRoute(
    "Plex",
    { query, _ -> server.search(query) },
    { art, w, h -> server.artworkUrl(art, w, h).toString() },
    destinations,
    selected,
    onSelect,
    onOpenGroup,
) { onOpenTitle(it.id) }

@Composable
fun SearchRoute(
    provider: String,
    find: suspend (String, Int) -> SearchResults,
    artwork: (Artwork, Int, Int) -> String?,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onOpenGroup: (SearchGroup) -> Unit,
    onOpenTitle: (Title) -> Unit,
) {
    val model = viewModel { SearchViewModel(find) }
    SearchContent(
        model,
        provider,
        artwork,
        destinations,
        selected,
        onSelect,
        onOpenGroup,
        onOpenTitle = onOpenTitle,
    )
}

@Composable
fun SearchRoute(
    shelf: PlexShelf,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    servers: ServerFilter?,
    onOpenGroup: (PlexServer, SearchGroup) -> Unit,
    onOpenTitle: (PlexServer, Title) -> Unit,
) {
    val model = viewModel { SearchViewModel() }
    LaunchedEffect(shelf.sources) { model.select(shelf) }
    val context = LocalContext.current.applicationContext
    val viewer =
        shelf.sources
            .firstOrNull()
            ?.server
            ?.storageId
    val describe = viewer?.let { viewModel(key = "describe/$it") { DescribeModel(context, it) } }
    LaunchedEffect(describe, shelf.sources) { describe?.check(shelf) }
    val open = { title: Title -> shelf.server(title.source?.storageId)?.let { onOpenTitle(it, title) } }
    if (describe?.open == true) {
        DescribeContent(describe, shelf, destinations, selected, onSelect) { open(it) }
        return
    }
    if (describe?.notice == true) PlayerDialog({ describe.answer(false) }) { DescribeNotice(describe::answer) }
    val onDescribe = describe?.takeIf { it.allowed }?.let { it::start }
    val openGroup = { group: SearchGroup -> shelf.server(group.source?.storageId)?.let { onOpenGroup(it, group) } }
    SearchContent(
        model,
        "Plex",
        shelf::artwork,
        destinations,
        selected,
        onSelect,
        { openGroup(it) },
        servers,
        onDescribe,
    ) { open(it) }
}

@Composable
private fun DescribeContent(
    model: DescribeModel,
    shelf: PlexShelf,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onOpenTitle: (Title) -> Unit,
) {
    val voice = rememberVoice("Describe a film or show", model::type)
    model.absent?.let { absent ->
        PlayerDialog({ model.ask(null) }) { AbsentTitle(absent, { model.save(shelf) }) { model.ask(null) } }
    }
    DescribeScreen(
        model.state,
        model.text,
        destinations,
        selected,
        onSelect,
        model::type,
        { model.find(shelf) },
        model::reject,
        model::close,
        remember { model.returnTo },
        voice = voice,
        artwork = shelf::artwork,
    ) { title ->
        if (title.available) {
            model.returnTo = title.cardId
            onOpenTitle(title)
        } else {
            model.ask(title)
        }
    }
}

/** Hands speech to the system recogniser, the Google TV remote's Assistant mic. Null without one. */
@Composable
private fun rememberVoice(
    prompt: String,
    heard: (String) -> Unit,
): (() -> Unit)? {
    val speech =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let(heard)
        }
    val context = LocalContext.current
    return remember {
        val intent =
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
        if (intent.resolveActivity(context.packageManager) != null) {
            {
                runCatching { speech.launch(intent) }
                Unit
            }
        } else {
            null
        }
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
    onOpenGroup: (SearchGroup) -> Unit,
    servers: ServerFilter? = null,
    onDescribe: ((String) -> Unit)? = null,
    onOpenTitle: (Title) -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val restore = remember { model.returnTo }
    var editing by remember { mutableStateOf(false) }
    val voice =
        rememberVoice("Search $provider library") {
            editing = false
            model.query(it)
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
        onDescribe = onDescribe,
        onOpenGroup = {
            model.returnTo = it.key
            onOpenGroup(it)
        },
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
    onDescribe: ((String) -> Unit)? = null,
    onOpenGroup: (SearchGroup) -> Unit = {},
    onOpenTitle: (Title) -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val queryField = remember { FocusRequester() }
    val titles = (state as? SearchState.Results)?.titles.orEmpty()
    val groups = (state as? SearchState.Results)?.groups.orEmpty()
    val restoreId =
        remember { restore?.takeIf { id -> titles.any { it.cardId == id } || groups.any { it.key == id } } }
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
        // With nothing typed, the field is the page. It moves up for the keyboard and the results.
        val stage = state == SearchState.Prompt && !editing && !touch()
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = if (stage) Alignment.CenterHorizontally else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(if (stage) 20.dp else 10.dp),
        ) {
            val drop by animateDpAsState(
                if (stage) 96.dp else 0.dp,
                PlayerTheme.defaultSpatial(),
                label = "Search field",
            )
            if (drop > 0.dp) Spacer(Modifier.height(drop))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                CatalogQueryField(
                    query = state.query,
                    prompt = if (touch()) "Search $provider" else "Search $provider library",
                    onQueryChange = onQuery,
                    editing = editing,
                    onStartEditing = { onEditing(true) },
                    onDoneEditing = {
                        keyboard?.hide()
                        onEditing(false)
                    },
                    focusRequester = queryField,
                    modifier = Modifier.weight(1f, fill = false),
                    maxWidth = if (stage) 560.dp else 400.dp,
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
            val describe = @Composable {
                if (onDescribe != null) PlayerButton(ButtonAction("Describe a title", { onDescribe(state.query) }))
            }
            when (state) {
                SearchState.Prompt -> {
                    if (recent.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            recent.forEach { query ->
                                FilterChip(query, false, { onQuery(query) }, icon = PlayerIcons.Clock)
                            }
                        }
                    }
                    describe()
                }

                is SearchState.Loading -> {
                    CatalogLoading()
                }

                is SearchState.Empty -> {
                    val describeIt = onDescribe?.let { ButtonAction("Describe a title", { it(state.query) }) }
                    CatalogStatus(
                        "No matches for “${state.query.trim()}”",
                        PlayerIcons.Search,
                        actions = listOfNotNull(describeIt),
                        takeFocus = false,
                    )
                }

                is SearchState.Error -> {
                    CatalogStatus(
                        "Can’t reach $provider",
                        PlayerIcons.Offline,
                        actions = listOf(ButtonAction("Try again", onRetry, primary = true)),
                        takeFocus = false,
                    )
                }

                is SearchState.Results -> {
                    val focus = restoreId.takeIf { firstQuery == state.query }
                    if (groups.isNotEmpty()) {
                        SearchGroups(groups, focus) {
                            keyboard?.hide()
                            onEditing(false)
                            onOpenGroup(it)
                        }
                    }
                    if (titles.isEmpty()) return@Column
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
                        subtitle = Title::typeAndYear,
                        poster = { it.poster?.let { art -> artwork(art, 288, 432) } },
                        focus = focus,
                        onPoster = { bitmap = it },
                        onOpen = {
                            keyboard?.hide()
                            onEditing(false)
                            onOpenTitle(it)
                        },
                        onHold = { holdMenu(it) },
                    )
                }
            }
        }
    }
}

/** People, collections and genres above the titles, each opening its own page. */
@Composable
private fun SearchGroups(
    groups: List<SearchGroup>,
    restore: String?,
    open: (SearchGroup) -> Unit,
) {
    val target = remember { groups.indexOfFirst { it.key == restore } }
    val row = rememberLazyListState(target.coerceAtLeast(0))
    val focus = remember { FocusRequester() }
    LazyRow(
        // Down from the wide field would otherwise land on whichever name sits below its middle.
        Modifier.bleed(6.dp).frostedEdges(row).focusRestorer(focus),
        row,
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(groups, key = { _, group -> group.key }) { index, group ->
            val icon =
                when (group.kind) {
                    SearchGroup.Kind.Person -> PlayerIcons.Account
                    SearchGroup.Kind.Genre -> PlayerIcons.Genre
                    SearchGroup.Kind.Collection -> PlayerIcons.Library
                }
            val label = listOfNotNull(group.name, group.source?.name).joinToString(" · ")
            val modifier = if (index == target.coerceAtLeast(0)) Modifier.focusRequester(focus) else Modifier
            PlayerButton(ButtonAction(label, { open(group) }, icon, cue = Cue.Open), modifier)
            if (index == target) LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }
}

internal fun Title.typeAndYear(): String? {
    val kind = kind
    // A server's name takes the place of the type.
    val type = { name: String -> name.takeIf { source == null } }
    val detail =
        when (kind) {
            is TitleKind.Movie -> listOfNotNull(type("Movie"), kind.year).joinToString(" · ")
            is TitleKind.Show -> listOfNotNull(type("TV show"), kind.year).joinToString(" · ")
            is TitleKind.Episode -> kind.show.ifBlank { "Episode" }
            else -> null
        }
    return caption(detail).ifEmpty { null }
}
