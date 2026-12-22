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
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CatalogFrame
import com.sammykins.player.core.designsystem.CatalogGrid
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.CatalogPoster
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.FilterChip
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PrefetchArtwork
import com.sammykins.player.core.designsystem.ServerFilter
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.refreshAction
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Destination
import com.sammykins.player.model.LibraryChoice
import com.sammykins.player.model.LibraryFilter
import com.sammykins.player.model.LibraryQuery
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.SectionKind
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.destination
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.plex.PlexShelf
import com.sammykins.player.plex.ShelfLibrary
import com.sammykins.player.plex.ShelfPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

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

/** One estimate per section and query. Measure row crossings, not pixels or remote key repeats. */
internal class FetchAhead {
    private var pageTime = Duration.ZERO
    private var rowTime = Duration.ZERO
    private var lastMove = TimeSource.Monotonic.markNow()
    private var lastRow = 0
    private var lastColumns = 0
    private var nearEnd = false

    private fun Duration.smooth(sample: Duration) = if (this == Duration.ZERO) sample else (this + sample) / 2

    fun loaded(time: Duration) {
        pageTime = pageTime.smooth(time)
        // The first layout after an append can reveal new rows without a scroll.
        lastColumns = 0
    }

    fun approaching(
        lastVisible: Int,
        columns: Int,
        lastPoster: Int,
    ): Boolean {
        val row = minOf(lastVisible, lastPoster) / columns
        val now = TimeSource.Monotonic.markNow()
        val elapsed = now - lastMove
        val moved = row - lastRow
        rowTime =
            if (columns == lastColumns && moved > 0 && elapsed < 1.seconds) {
                rowTime.smooth(elapsed / moved)
            } else {
                Duration.ZERO
            }
        lastMove = now
        lastRow = row
        lastColumns = columns

        // Allow one spare row, but don't chase a fling or chain requests for duplicate-only pages.
        val predicted = if (rowTime == Duration.ZERO) 0.0 else pageTime / rowTime
        val lead = ceil(predicted + 1).toInt().coerceIn(2, 8)
        val wasNear = nearEnd
        nearEnd = lastPoster - lastVisible <= lead * columns
        return nearEnd && !wasNear
    }
}

/** Only composed cards request a count. Never share a count between viewers or refreshes. */
internal class GroupSizes(
    private val read: (String) -> Int,
) {
    private val requests = Semaphore(2)
    private val sizes = mutableMapOf<String, Int>()
    var revision by mutableIntStateOf(0)
        private set

    fun clear() {
        sizes.clear()
        revision++
    }

    suspend fun get(id: String): Int? =
        requests.withPermit {
            val version = revision
            sizes[id] ?: try {
                withContext(Dispatchers.IO) { read(id) }.also { if (revision == version) sizes[id] = it }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
}

private class LibraryViewModel(
    val server: ShelfLibrary,
    private val preferences: SharedPreferences,
) : ViewModel() {
    private val mutableState = MutableStateFlow<LibraryState>(LibraryState.Loading)
    val state = mutableState.asStateFlow()
    var returnTo: String? = null
    private var request: Job? = null
    private var loadedPage: ShelfPage? = null
    private var fetchAhead = FetchAhead()
    val sizes = GroupSizes(server::collectionSize)
    private var revision = server.libraryRevision
    private var loadedAt = System.nanoTime()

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
        sizes.clear()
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
                    sections == null -> {
                        mutableState.value = LibraryState.Error
                    }

                    sections.isEmpty() -> {
                        mutableState.value = LibraryState.NoLibraries
                    }

                    else -> {
                        val last = preferences.all["lastSection"] as? String
                        open(sections, sections.firstOrNull { it.id == last } ?: sections.first())
                    }
                }
            }
    }

    fun select(section: LibrarySection) {
        val current = mutableState.value as? LibraryState.Browse ?: return
        if (section !in current.sections) return
        preferences.edit { putString("lastSection", section.id) }
        if (section == current.section) return
        open(current.sections, section)
    }

    private fun open(
        sections: List<LibrarySection>,
        section: LibrarySection,
    ) {
        returnTo = null
        sizes.clear()
        loadPage(LibraryState.Browse(sections, section, LibraryState.Page.Loading, preferences.query(section.id)), 0)
    }

    fun applyQuery(query: LibraryQuery) {
        val current = mutableState.value as? LibraryState.Browse ?: return
        if (query == current.query) return
        preferences.save(current.section.id, query)
        returnTo = null
        loadPage(current.copy(query = query), 0)
    }

    fun onViewport(
        lastVisible: Int,
        columns: Int,
    ) {
        val current = mutableState.value as? LibraryState.Browse ?: return
        val page = current.page as? LibraryState.Page.Titles ?: return
        if (page.more !is LibraryState.More.Available) return
        if (fetchAhead.approaching(lastVisible, columns, page.items.lastIndex)) more()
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
                return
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
        val shown = screen.page as? LibraryState.Page.Titles
        val pending = shown?.more as? LibraryState.More.Loading
        val through =
            when {
                !refresh -> 0
                pending != null -> pending.offset + 1
                else -> loadedPage?.loadedCount ?: 0
            }
        val readingRevision = server.libraryRevision
        if (!refresh) {
            val loading =
                if (offset == 0) {
                    loadedPage = null
                    fetchAhead = FetchAhead()
                    LibraryState.Page.Loading
                } else {
                    LibraryState.Page.Titles(existing, LibraryState.More.Loading(offset))
                }
            mutableState.value = screen.copy(page = loading)
        }
        request =
            viewModelScope.launch {
                val started = TimeSource.Monotonic.markNow()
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
                if (page == null && refresh && screen.page !is LibraryState.Page.Loading) {
                    // A refresh replaces any in-flight append. Let the viewer request that page again.
                    if (pending != null) {
                        mutableState.value =
                            screen.copy(page = shown.copy(more = LibraryState.More.Available(pending.offset)))
                    }
                    return@launch
                }
                if (page != null) {
                    // Refresh may read several pages. Background copy matching doesn't delay the grid.
                    if (!refresh) fetchAhead.loaded(started.elapsedNow())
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
) = LibraryRoute(
    PlexShelf(server),
    destinations,
    selected,
    onSelect,
    { _, destination -> onOpen(destination) },
) { _, title, watched ->
    onWatchChange(title, watched)
}

@Composable
fun LibraryRoute(
    shelf: PlexShelf,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onOpen: (PlexServer, Destination) -> Unit,
    servers: ServerFilter? = null,
    onLiveTv: ((PlexServer) -> Unit)? = null,
    onWatchChange: suspend (PlexServer, Title, Boolean) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val connections = shelf.sources.joinToString(":") { "${it.server.storageId}:${System.identityHashCode(it.server)}" }
    val model =
        viewModel(key = "library:$connections") {
            // Keep existing single-server preferences. A list of machine IDs can exceed the filename limit.
            val ids = shelf.sources.map { it.server.storageId }.sorted()
            val id = ids.singleOrNull() ?: "all:${UUID.nameUUIDFromBytes(ids.joinToString(":").toByteArray())}"
            LibraryViewModel(ShelfLibrary(shelf), context.getSharedPreferences("library-$id", Context.MODE_PRIVATE))
        }
    val state by key(model) { model.state.collectAsStateWithLifecycle() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(model, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                runCatching { model.check() }
                delay(60_000)
            }
        }
    }
    val restore = remember(model) { model.returnTo }
    var held by remember(model) { mutableStateOf<Title?>(null) }
    held?.let { title ->
        val source = shelf.server(title.source?.storageId) ?: return@let
        LibraryWatched(
            { show -> source.children(show.id) },
            title,
            { target, watched -> onWatchChange(source, target, watched) },
        ) { held = null }
    }
    LibraryScreen(
        state,
        destinations,
        selected,
        onSelect,
        model::select,
        model::onViewport,
        model::more,
        model::loadSections,
        restore,
        artwork = shelf::artwork,
        groupSize = { (it.kind as? TitleKind.Playlist)?.size ?: model.sizes.get(it.cardId) },
        countsRevision = model.sizes.revision,
        refresh = refreshAction("library") { model.check(manual = true) },
        onApply = model::applyQuery,
        onHold = { held = it },
        choices = model.server::libraryChoices,
        servers = servers,
        onLiveTv =
            shelf.sources.singleOrNull()?.server?.let { server ->
                liveEntry(server, onLiveTv?.let { open -> { open(server) } }) { server.liveTv.channels().isNotEmpty() }
            },
    ) { title ->
        title.destination?.let {
            val source = shelf.server(title.source?.storageId) ?: return@let
            model.returnTo = title.cardId
            onOpen(source, it)
        }
    }
}

@Composable
internal fun liveEntry(
    server: Any,
    open: (() -> Unit)?,
    available: () -> Boolean,
): (() -> Unit)? {
    if (open == null) return null
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val probe by rememberUpdatedState(available)
    var visible by remember(server) { mutableStateOf(false) }
    LaunchedEffect(server, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                visible = withContext(Dispatchers.IO) { runCatching(probe).getOrDefault(false) }
                delay(60_000)
            }
        }
    }
    return open.takeIf { visible }
}

@Composable
internal fun LibraryScreen(
    state: LibraryState,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onSection: (LibrarySection) -> Unit,
    onViewport: (Int, Int) -> Unit,
    onMore: () -> Unit,
    onRetry: () -> Unit,
    restore: String?,
    artwork: (Artwork, Int, Int) -> String? = { _, _, _ -> null },
    groupSize: suspend (Title) -> Int? = { null },
    countsRevision: Int = 0,
    refresh: ButtonAction = ButtonAction("Refresh library", {}, PlayerIcons.Refresh, iconOnly = true),
    onApply: (LibraryQuery) -> Unit = {},
    onHold: (Title) -> Unit = {},
    choices: suspend (LibrarySection, LibraryFilter) -> List<LibraryChoice> = { _, _ -> emptyList() },
    servers: ServerFilter? = null,
    onLiveTv: (() -> Unit)? = null,
    onOpenTitle: (Title) -> Unit,
) {
    val titles = ((state as? LibraryState.Browse)?.page as? LibraryState.Page.Titles)?.items.orEmpty()
    var focused by remember(titles.isEmpty()) { mutableStateOf<Pair<Int, String>?>(null) }
    // Read focus in the artwork callbacks, without rebuilding every visible card on each move.
    val focusedIndex by remember(titles) {
        derivedStateOf {
            focused?.let { (position, id) ->
                if (titles.getOrNull(position)?.cardId == id) position else titles.indexOfFirst { it.cardId == id }
            } ?: -1
        }
    }
    var bitmap by remember(titles.isEmpty()) { mutableStateOf<ImageBitmap?>(null) }
    val readGroupSize by rememberUpdatedState(groupSize)
    CatalogFrame(
        destinations,
        selected,
        onSelect,
        bitmap,
        servers = servers,
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!touch() || state !is LibraryState.Browse) {
                    PlayerText("Library", Modifier.weight(1f), style = PlayerTheme.type.headline, maxLines = 1)
                }
                if (state is LibraryState.Browse &&
                    state.section.kind != SectionKind.Collections && state.section.kind != SectionKind.Playlists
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
                    if (onLiveTv == null) {
                        CatalogMessage("No movie or TV libraries on this server.")
                    } else {
                        val first = remember { FocusRequester() }
                        PlayerButton(ButtonAction("Live TV", onLiveTv, primary = true), Modifier.focusRequester(first))
                        LaunchedEffect(Unit) { first.requestFocus() }
                    }
                }

                LibraryState.Error -> {
                    CatalogMessage("Can’t reach the server.", retry = onRetry)
                }

                is LibraryState.Browse -> {
                    val initial = remember { FocusRequester() }
                    val sectionIndex = state.sections.indexOf(state.section)
                    val restoreIndex =
                        remember(titles, restore) {
                            if (restore == null) -1 else titles.indexOfFirst { it.cardId == restore }
                        }
                    val restoreId = titles.getOrNull(restoreIndex)?.cardId
                    var initialFocusSet by remember { mutableStateOf(false) }
                    val sections = rememberLazyListState(initialFirstVisibleItemIndex = sectionIndex)
                    val live = onLiveTv != null
                    LaunchedEffect(live) {
                        // The async probe inserts a chip before the keyed section anchored at the start.
                        if (live && sectionIndex == 0 && sections.firstVisibleItemIndex <= 1 &&
                            sections.firstVisibleItemScrollOffset == 0 && !sections.isScrollInProgress
                        ) {
                            sections.scrollToItem(0)
                        }
                    }
                    val page = state.page
                    val feedback = PlayerTheme.feedback
                    LazyRow(
                        state = sections,
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 5.dp),
                        modifier = Modifier.frostedEdges(sections).focusGroup(),
                    ) {
                        if (onLiveTv != null) {
                            item { FilterChip("Live TV", selected = false, onClick = onLiveTv) }
                        }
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
                        if (page is LibraryState.Page.Titles) {
                            item {
                                val total =
                                    if (page.more ==
                                        LibraryState.More.End
                                    ) {
                                        count(titles.size)
                                    } else {
                                        "${titles.size} loaded"
                                    }
                                PlayerText(
                                    total,
                                    style = PlayerTheme.type.label,
                                    color = PlayerTheme.colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    key(servers?.selected, state.section.id, state.query) {
                        when (page) {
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
                                val grid =
                                    rememberLazyGridState(initialFirstVisibleItemIndex = restoreIndex.coerceAtLeast(0))
                                val previous = remember { FocusRequester() }
                                val posters = remember { mutableMapOf<Int, FocusRequester>() }
                                val scope = rememberCoroutineScope()
                                var restored by remember { mutableStateOf(false) }
                                val lastPoster = page.items.lastIndex
                                val poster = { title: Title -> title.poster?.let { artwork(it, 288, 432) } }
                                PrefetchArtwork(grid) { titles.getOrNull(it)?.let(poster) }
                                if (page.more is LibraryState.More.Available) {
                                    LaunchedEffect(grid, lastPoster, onViewport) {
                                        snapshotFlow {
                                            val layout = grid.layoutInfo
                                            layout.visibleItemsInfo.lastOrNull()?.let { it.index to layout.maxSpan }
                                        }.filterNotNull().collect { (index, columns) -> onViewport(index, columns) }
                                    }
                                }
                                CatalogGrid(grid, horizontalPadding = 10.dp) { rows ->
                                    itemsIndexed(page.items, key = { _, item -> item.cardId }) { position, item ->
                                        var image by remember { mutableStateOf<ImageBitmap?>(null) }
                                        val requester =
                                            if (item.cardId ==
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
                                            asRow = rows,
                                            subtitle =
                                                item
                                                    .caption(
                                                        when (val kind = item.kind) {
                                                            is TitleKind.Movie -> {
                                                                item.yearLabel(kind.year)
                                                            }

                                                            is TitleKind.Show -> {
                                                                item.yearLabel(kind.year)
                                                            }

                                                            is TitleKind.Collection, is TitleKind.Playlist -> {
                                                                val size by produceState<Int?>(
                                                                    null,
                                                                    item,
                                                                    countsRevision,
                                                                ) {
                                                                    value = readGroupSize(item)
                                                                }
                                                                size?.let(::count).orEmpty()
                                                            }

                                                            else -> {
                                                                null
                                                            }
                                                        },
                                                    ).ifEmpty { null },
                                            url = remember(item.poster, poster) { poster(item) },
                                            onClick = { onOpenTitle(item) },
                                            onLongClick =
                                                if (item.kind is TitleKind.Movie ||
                                                    item.kind is TitleKind.Show
                                                ) {
                                                    { onHold(item) }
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
                                                        val target =
                                                            when {
                                                                down && rowStart + columns <= lastPoster -> {
                                                                    minOf(position + columns, lastPoster)
                                                                }

                                                                !down && rowStart > 0 -> {
                                                                    position - columns
                                                                }

                                                                down && page.more is LibraryState.More.Loading -> {
                                                                    return@onPreviewKeyEvent true
                                                                }

                                                                else -> {
                                                                    return@onPreviewKeyEvent false
                                                                }
                                                            }
                                                        val first = event.nativeKeyEvent.repeatCount == 0

                                                        fun focusTarget(): Boolean {
                                                            if (posters[target]?.requestFocus() != true) return false
                                                            if (first) feedback.play(Cue.Move)
                                                            return true
                                                        }

                                                        // Compose's offscreen focus search can choose the first poster it finds.
                                                        // Bring the adjacent row in before asking for its exact column.
                                                        if (!focusTarget()) {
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
                                                                focusTarget()
                                                            }
                                                        }
                                                        true
                                                    }.onFocusChanged {
                                                        if (it.isFocused) {
                                                            val tag = "PlayerFocus"
                                                            if (Log.isLoggable(tag, Log.DEBUG)) Log.d(tag, "library")
                                                            focused = position to item.cardId
                                                            bitmap = image
                                                        }
                                                    },
                                            onImage = {
                                                image = it
                                                if (position == focusedIndex || (focusedIndex < 0 && position == 0)) {
                                                    bitmap = it
                                                }
                                            },
                                        )
                                        if (item.cardId == restoreId) {
                                            LaunchedEffect(Unit) { if (!restored) restored = previous.requestFocus() }
                                        }
                                    }
                                    if (page.more != LibraryState.More.End) {
                                        item(key = "more", span = { GridItemSpan(maxLineSpan) }) {
                                            val isTouch = touch()
                                            val load = {
                                                // Return focus before replacing this button with the spinner.
                                                if (!isTouch) {
                                                    val last = posters[lastPoster]
                                                    (posters[focusedIndex] ?: last)?.requestFocus()
                                                }
                                                onMore()
                                            }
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
                                                            PlayerButton(ButtonAction("Try again", onClick = load))
                                                            PlayerText("Can’t load more titles.")
                                                        }
                                                    }

                                                    else -> {
                                                        PlayerButton(ButtonAction("Load more", onClick = load))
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
