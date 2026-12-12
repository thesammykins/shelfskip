package com.sammykins.player.feature.library

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CatalogFrame
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.CatalogPoster
import com.sammykins.player.core.designsystem.FilterChip
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.refreshAction
import com.sammykins.player.core.designsystem.rememberPosterSeed
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Destination
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.SectionKind
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.destination
import com.sammykins.player.plex.LibraryChoice
import com.sammykins.player.plex.LibraryFilter
import com.sammykins.player.plex.LibraryPage
import com.sammykins.player.plex.LibraryQuery
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal sealed interface LibraryState {
    data object Loading : LibraryState

    data object NoLibraries : LibraryState

    data object Error : LibraryState

    data class Browse(
        val sections: List<LibrarySection>,
        val section: LibrarySection,
        val page: Page,
        val query: LibraryQuery = LibraryQuery(),
    ) : LibraryState

    sealed interface Page {
        data object Loading : Page

        data object Error : Page

        data object Empty : Page

        data class Titles(
            val items: List<Title>,
            val more: More,
        ) : Page
    }

    sealed interface More {
        data object End : More

        data class Available(
            val offset: Int,
        ) : More

        data class Loading(
            val offset: Int,
        ) : More

        data class Error(
            val offset: Int,
        ) : More
    }
}

private class LibraryViewModel(
    private val server: PlexServer,
    private val preferences: SharedPreferences,
) : ViewModel() {
    private val mutableState = MutableStateFlow<LibraryState>(LibraryState.Loading)
    val state = mutableState.asStateFlow()
    var returnTo: String? = null
    private var request: Job? = null
    private var loadedPage: LibraryPage? = null
    private val collectionSizes = mutableMapOf<String, Int>()
    private val countRequests = Semaphore(2)
    private var revision = server.libraryRevision
    private var loadedAt = System.nanoTime()
    var countsRevision by mutableIntStateOf(0)
        private set

    suspend fun check(manual: Boolean = false) {
        val before = mutableState.value as? LibraryState.Browse ?: return
        if (manual) server.scanLibrary(before.section)
        val sections =
            withContext(Dispatchers.IO) {
                if (!manual) {
                    server.sections()
                    if (revision == server.libraryRevision &&
                        System.nanoTime() - loadedAt < 300_000_000_000L
                    ) {
                        return@withContext null
                    }
                }
                server.browseSections()
            } ?: return
        val current = mutableState.value as? LibraryState.Browse ?: return
        if (current.section != before.section) return
        collectionSizes.clear()
        countsRevision++
        val section = sections.firstOrNull { it.id == current.section.id }
        when {
            sections.isEmpty() -> {
                request?.cancel()
                mutableState.value = LibraryState.NoLibraries
            }

            section == null -> {
                open(sections, sections.first())
            }

            else -> {
                loadPage(current.copy(sections = sections, section = section), 0, refresh = true)
            }
        }
        if (manual) request?.join()
    }

    init {
        loadSections()
        viewModelScope.launch {
            server.viewingProgressChanges.collect {
                val current = mutableState.value as? LibraryState.Browse ?: return@collect
                if (current.section.kind == SectionKind.Movies || current.section.kind == SectionKind.Shows) {
                    loadPage(current, 0, refresh = current.page is LibraryState.Page.Titles)
                }
            }
        }
    }

    fun loadSections() {
        request?.cancel()
        mutableState.value = LibraryState.Loading
        request =
            viewModelScope.launch {
                val sections =
                    withContext(Dispatchers.IO) {
                        runCatching { server.browseSections() }
                    }.getOrNull()
                when {
                    sections == null -> mutableState.value = LibraryState.Error
                    sections.isEmpty() -> mutableState.value = LibraryState.NoLibraries
                    else -> open(sections, sections.first())
                }
            }
    }

    fun select(section: LibrarySection) {
        val current = mutableState.value as? LibraryState.Browse ?: return
        if (section == current.section) return
        open(current.sections, section)
    }

    private fun open(
        sections: List<LibrarySection>,
        section: LibrarySection,
    ) {
        returnTo = null
        collectionSizes.clear()
        loadPage(LibraryState.Browse(sections, section, LibraryState.Page.Loading, preferences.query(section.id)), 0)
    }

    fun applyQuery(query: LibraryQuery) {
        val current = mutableState.value as? LibraryState.Browse ?: return
        if (query == current.query) return
        preferences.save(current.section.id, query)
        returnTo = null
        loadPage(current.copy(query = query), 0)
    }

    suspend fun collectionSize(id: String): Int? =
        countRequests.withPermit {
            collectionSizes[id] ?: try {
                withContext(Dispatchers.IO) { server.collectionSize(id) }.also { collectionSizes[id] = it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

    fun more() {
        val current = mutableState.value as? LibraryState.Browse ?: return
        when (val page = current.page) {
            LibraryState.Page.Error -> {
                loadPage(current, 0)
            }

            is LibraryState.Page.Titles -> {
                when (val more = page.more) {
                    is LibraryState.More.Available -> loadPage(current, more.offset, page.items)
                    is LibraryState.More.Error -> loadPage(current, more.offset, page.items)
                    else -> Unit
                }
            }

            else -> {
                Unit
            }
        }
    }

    private fun loadPage(
        screen: LibraryState.Browse,
        offset: Int,
        existing: List<Title> = emptyList(),
        refresh: Boolean = false,
    ) {
        request?.cancel()
        val previous = loadedPage.takeIf { offset > 0 }
        val through = if (refresh) loadedPage?.nextOffset ?: loadedPage?.titles?.size ?: 0 else 0
        val readingRevision = server.libraryRevision
        if (!refresh && offset == 0) loadedPage = null
        if (!refresh) {
            val loading =
                if (offset ==
                    0
                ) {
                    LibraryState.Page.Loading
                } else {
                    LibraryState.Page.Titles(existing, LibraryState.More.Loading(offset))
                }
            mutableState.value = screen.copy(page = loading)
        }
        request =
            viewModelScope.launch {
                val page =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            var result = server.libraryPage(screen.section, previous, screen.query)
                            // Preserve every loaded row, even when a filter removes a title from an earlier page.
                            while ((result.nextOffset ?: Int.MAX_VALUE) < through) {
                                ensureActive()
                                result = server.libraryPage(screen.section, result, screen.query)
                            }
                            result
                        }.getOrNull()
                    }
                if (page == null && refresh && screen.page !is LibraryState.Page.Loading) return@launch
                if (page != null) {
                    loadedPage = page
                    if (offset == 0) {
                        revision = readingRevision
                        loadedAt = System.nanoTime()
                    }
                }
                val titles = page?.titles.orEmpty()
                val result =
                    when {
                        page == null && offset == 0 -> {
                            LibraryState.Page.Error
                        }

                        page == null -> {
                            LibraryState.Page.Titles(existing, LibraryState.More.Error(offset))
                        }

                        titles.isEmpty() && page.nextOffset == null -> {
                            LibraryState.Page.Empty
                        }

                        else -> {
                            LibraryState.Page.Titles(
                                titles,
                                page.nextOffset?.let(LibraryState.More::Available) ?: LibraryState.More.End,
                            )
                        }
                    }
                mutableState.value = screen.copy(page = result)
                if (page != null && result is LibraryState.Page.Titles) {
                    val merged =
                        withContext(Dispatchers.IO) { runCatching { server.mergeLibraryCopies(page) }.getOrNull() }
                    if (merged != null) {
                        loadedPage = merged
                        mutableState.value = screen.copy(page = result.copy(items = merged.titles))
                    }
                }
            }
    }
}

private fun count(size: Int) = if (size == 1) "1 title" else "$size titles"

private fun Title.yearLabel(year: Int?) =
    when {
        !watched -> year?.toString()
        year == null -> "Watched"
        else -> "$year · Watched"
    }

@Composable
fun LibraryRoute(
    server: PlexServer,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onOpen: (Destination) -> Unit,
    onWatchChange: suspend (Title, Boolean) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val model =
        viewModel(key = "library:${System.identityHashCode(server)}") {
            LibraryViewModel(server, context.getSharedPreferences("library-${server.storageId}", Context.MODE_PRIVATE))
        }
    val state by model.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(model, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                runCatching { model.check() }
                delay(60_000)
            }
        }
    }
    val restore = remember { model.returnTo }
    var held by remember { mutableStateOf<Title?>(null) }
    held?.let { LibraryWatched(server, it, onWatchChange) { held = null } }
    LibraryScreen(
        state,
        destinations,
        selected,
        onSelect,
        model::select,
        model::more,
        model::loadSections,
        restore,
        artwork = { art, width, height -> server.artworkUrl(art, width, height).toString() },
        collectionSize = model::collectionSize,
        countsRevision = model.countsRevision,
        refresh = refreshAction("library") { model.check(manual = true) },
        onApply = model::applyQuery,
        onHold = { held = it },
        choices = { section, filter -> withContext(Dispatchers.IO) { server.libraryChoices(section, filter) } },
    ) { title ->
        title.destination?.let {
            model.returnTo = title.id
            onOpen(it)
        }
    }
}

@Composable
internal fun LibraryScreen(
    state: LibraryState,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onSection: (LibrarySection) -> Unit,
    onMore: () -> Unit,
    onRetry: () -> Unit,
    restore: String?,
    artwork: (Artwork, Int, Int) -> String? = { _, _, _ -> null },
    collectionSize: suspend (String) -> Int? = { null },
    countsRevision: Int = 0,
    refresh: ButtonAction = ButtonAction("Refresh library", {}, PlayerIcons.Refresh, iconOnly = true),
    onApply: (LibraryQuery) -> Unit = {},
    onHold: (Title) -> Unit = {},
    choices: suspend (LibrarySection, LibraryFilter) -> List<LibraryChoice> = { _, _ -> emptyList() },
    onOpenTitle: (Title) -> Unit,
) {
    val titles = ((state as? LibraryState.Browse)?.page as? LibraryState.Page.Titles)?.items.orEmpty()
    var focused by remember { mutableStateOf<Title?>(null) }
    val current = focused?.takeIf { it in titles }
    var bitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    val readCollectionSize by rememberUpdatedState(collectionSize)
    CatalogFrame(
        destinations,
        selected,
        onSelect,
        current?.backdrop?.let { artwork(it, 1280, 720) },
        rememberPosterSeed(
            bitmap.takeIf {
                current !=
                    null
            },
        ),
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!touch() || state !is LibraryState.Browse) {
                    PlayerText("Library", Modifier.weight(1f), style = PlayerTheme.type.headline, maxLines = 1)
                }
                if (state is LibraryState.Browse &&
                    (state.section.kind == SectionKind.Movies || state.section.kind == SectionKind.Shows)
                ) {
                    val section = state.section
                    // Measure Refresh before the controls on a narrow screen.
                    Box(if (touch()) Modifier.weight(1f, fill = false) else Modifier) {
                        key(section.id) { LibraryControls(state.query, { choices(section, it) }, onApply) }
                    }
                }
                if (state is LibraryState.Browse) PlayerButton(refresh)
            }
            when (state) {
                LibraryState.Loading -> {
                    Loading(Modifier.padding(top = 16.dp))
                }

                LibraryState.NoLibraries -> {
                    CatalogMessage("No movie or TV libraries on this server.")
                }

                LibraryState.Error -> {
                    CatalogMessage("Can’t reach Plex.", retry = onRetry)
                }

                is LibraryState.Browse -> {
                    val initial = remember { FocusRequester() }
                    val sectionIndex = state.sections.indexOf(state.section)
                    val restoreId = restore?.takeIf { id -> titles.any { it.id == id } }
                    var initialFocusSet by remember { mutableStateOf(false) }
                    val sections = rememberLazyListState(initialFirstVisibleItemIndex = sectionIndex)
                    LazyRow(
                        state = sections,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 5.dp),
                        modifier = Modifier.focusGroup(),
                    ) {
                        items(state.sections, key = { it.id }) { section ->
                            FilterChip(
                                section.name,
                                selected = section == state.section,
                                onClick = { onSection(section) },
                                modifier = if (section == state.section) Modifier.focusRequester(initial) else Modifier,
                            )
                            if (section == state.section) {
                                LaunchedEffect(Unit) {
                                    if (restoreId == null && !initialFocusSet) initialFocusSet = initial.requestFocus()
                                }
                            }
                        }
                    }
                    key(state.section.id, state.query) {
                        when (val page = state.page) {
                            LibraryState.Page.Loading -> {
                                Loading(Modifier.padding(top = 16.dp))
                            }

                            LibraryState.Page.Empty -> {
                                if (state.query.filterCount == 0) {
                                    CatalogMessage("No titles in this library.")
                                } else {
                                    PlayerText("No matching titles.")
                                    PlayerButton(
                                        ButtonAction(
                                            "Clear filters",
                                            { onApply(LibraryQuery(state.query.sort, state.query.descending)) },
                                        ),
                                    )
                                }
                            }

                            LibraryState.Page.Error -> {
                                CatalogMessage("Can’t load this library.", retry = onMore)
                            }

                            is LibraryState.Page.Titles -> {
                                if (page.items.isNotEmpty()) {
                                    LaunchedEffect(Unit) { Log.d("PlayerPerf", "library-ready") }
                                }
                                val index = page.items.indexOfFirst { it.id == restoreId }.coerceAtLeast(0)
                                val grid = rememberLazyGridState(initialFirstVisibleItemIndex = index)
                                val previous = remember { FocusRequester() }
                                val posters = remember { mutableMapOf<Int, FocusRequester>() }
                                val scope = rememberCoroutineScope()
                                var restored by remember { mutableStateOf(false) }
                                LazyVerticalGrid(
                                    columns = GridCells.Adaptive(104.dp),
                                    state = grid,
                                    modifier = Modifier.frostedEdges(grid, vertical = true),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 14.dp),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(20.dp),
                                ) {
                                    itemsIndexed(page.items, key = { _, item -> item.id }) { position, item ->
                                        var image by remember { mutableStateOf<ImageBitmap?>(null) }
                                        val requester =
                                            if (item.id ==
                                                restoreId
                                            ) {
                                                previous
                                            } else {
                                                remember { FocusRequester() }
                                            }
                                        DisposableEffect(position, requester) {
                                            posters[position] = requester
                                            onDispose { posters.remove(position, requester) }
                                        }
                                        CatalogPoster(
                                            title = item.name,
                                            subtitle =
                                                when (val kind = item.kind) {
                                                    is TitleKind.Movie -> {
                                                        item.yearLabel(kind.year)
                                                    }

                                                    is TitleKind.Show -> {
                                                        item.yearLabel(kind.year)
                                                    }

                                                    is TitleKind.Collection -> {
                                                        // Load only composed cards; scrolling and poster focus never wait on Plex.
                                                        val size by produceState<Int?>(null, item.id, countsRevision) {
                                                            value =
                                                                readCollectionSize(item.id)
                                                        }
                                                        size?.let(::count).orEmpty()
                                                    }

                                                    is TitleKind.Playlist -> {
                                                        count(kind.size)
                                                    }

                                                    else -> {
                                                        null
                                                    }
                                                },
                                            url = item.poster?.let { artwork(it, 288, 432) },
                                            onClick = { onOpenTitle(item) },
                                            onLongClick =
                                                if (item.kind is TitleKind.Movie ||
                                                    item.kind is TitleKind.Show
                                                ) {
                                                    ({ onHold(item) })
                                                } else {
                                                    null
                                                },
                                            focusModifier =
                                                Modifier
                                                    .focusRequester(requester)
                                                    .onPreviewKeyEvent { event ->
                                                        val down = event.key == Key.DirectionDown
                                                        if (event.type != KeyEventType.KeyDown ||
                                                            (!down && event.key != Key.DirectionUp)
                                                        ) {
                                                            return@onPreviewKeyEvent false
                                                        }
                                                        val layout = grid.layoutInfo
                                                        val columns = layout.maxSpan
                                                        if (columns == 0) return@onPreviewKeyEvent false
                                                        val rowStart = position - position % columns
                                                        val last = page.items.lastIndex
                                                        val target =
                                                            when {
                                                                down && rowStart + columns <= last -> {
                                                                    minOf(position + columns, last)
                                                                }

                                                                !down && rowStart > 0 -> {
                                                                    position - columns
                                                                }

                                                                else -> {
                                                                    return@onPreviewKeyEvent false
                                                                }
                                                            }
                                                        // Compose's offscreen focus search can choose the first poster it finds.
                                                        // Bring the adjacent row in before asking for its exact column.
                                                        if (posters[target]?.requestFocus() != true) {
                                                            val source =
                                                                layout.visibleItemsInfo.firstOrNull {
                                                                    it.index ==
                                                                        position
                                                                }
                                                            scope.launch {
                                                                if (source == null) {
                                                                    grid.scrollToItem(target)
                                                                } else {
                                                                    val step =
                                                                        source.size.height + layout.mainAxisItemSpacing
                                                                    grid.scrollBy(
                                                                        if (down) step.toFloat() else -step.toFloat(),
                                                                    )
                                                                }
                                                                posters[target]?.requestFocus()
                                                            }
                                                        }
                                                        true
                                                    }.onFocusChanged {
                                                        if (it.isFocused) {
                                                            val tag = "PlayerFocus"
                                                            if (Log.isLoggable(tag, Log.DEBUG)) Log.d(tag, "library")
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
                                    if (page.more != LibraryState.More.End) {
                                        item(key = "more", span = { GridItemSpan(maxLineSpan) }) {
                                            Box(contentAlignment = Alignment.CenterStart) {
                                                when (page.more) {
                                                    is LibraryState.More.Loading -> {
                                                        Loading()
                                                    }

                                                    is LibraryState.More.Error -> {
                                                        Row(
                                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                        ) {
                                                            PlayerButton(ButtonAction("Try again", onClick = onMore))
                                                            PlayerText("Can’t load more titles.")
                                                        }
                                                    }

                                                    else -> {
                                                        PlayerButton(ButtonAction("Load more", onClick = onMore))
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
        }
    }
}
