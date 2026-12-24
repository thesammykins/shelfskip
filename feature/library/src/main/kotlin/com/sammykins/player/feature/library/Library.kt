package com.sammykins.player.feature.library

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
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
import com.sammykins.player.core.designsystem.listPoster
import com.sammykins.player.core.designsystem.refreshAction
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.core.designsystem.workAction
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Destination
import com.sammykins.player.model.LibraryChoice
import com.sammykins.player.model.LibraryFilter
import com.sammykins.player.model.LibraryQuery
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.LibraryView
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

    var list by mutableStateOf(preferences.list)
        private set

    fun showAsList(on: Boolean) {
        list = on
        preferences.list = on
    }

    /** Details can choose another library while this page waits behind it. */
    fun follow() {
        val last = preferences.all["lastSection"]
        (mutableState.value as? LibraryState.Browse)?.sections?.find { it.id == last }?.let(::select)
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

    suspend fun queue(shuffle: Boolean): List<Title> {
        val current = mutableState.value as? LibraryState.Browse ?: return emptyList()
        return withContext(Dispatchers.IO) { server.queue(current.section, current.query, shuffle) }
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

/** Plays the library's titles in order, or shuffled. A show stands for one of its episodes, picked at random. */
typealias PlayTitles = suspend (titles: List<Title>, shuffle: Boolean, unwatched: Boolean) -> Unit

/** Play and Shuffle for the titles on show. Shows only shuffle: their order is not an order to watch in. */
@Composable
internal fun PlayTitles.actions(
    state: LibraryState,
    queue: suspend (Boolean) -> List<Title>,
): List<ButtonAction> {
    val browse = state as? LibraryState.Browse
    val unwatched = browse?.query?.unwatched == true
    val failure = "Couldn’t play this library"
    val play =
        workAction("Play these titles", "Starting", PlayerIcons.Play, failure) { this(queue(false), false, unwatched) }
    val shuffle =
        workAction("Shuffle", "Shuffling", PlayerIcons.Shuffle, failure) { this(queue(true), true, unwatched) }
    if (browse?.page !is LibraryState.Page.Titles) return emptyList()
    return when (browse.section.kind) {
        SectionKind.Movies, SectionKind.Other -> listOf(play, shuffle)
        SectionKind.Shows -> listOf(shuffle)
        SectionKind.Collections, SectionKind.Playlists -> emptyList()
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
    playTitles: PlayTitles? = null,
    pins: LibraryPins? = null,
    onWatchChange: suspend (PlexServer, Title, Boolean) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val connections = shelf.sources.joinToString(":") { "${it.server.storageId}:${System.identityHashCode(it.server)}" }
    val model =
        viewModel(key = "library:$connections") {
            LibraryViewModel(ShelfLibrary(shelf), context.libraryPreferences(shelf))
        }
    LaunchedEffect(model) { model.follow() }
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
        playback = playTitles?.actions(state, model::queue).orEmpty(),
        onApply = model::applyQuery,
        onHold = { held = it },
        choices = model.server::libraryChoices,
        servers = servers,
        list = model.list,
        onList = model::showAsList,
        pins = pins,
    ) { title ->
        title.destination?.let {
            val source = shelf.server(title.source?.storageId) ?: return@let
            model.returnTo = title.cardId
            onOpen(source, it)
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
    onViewport: (Int, Int) -> Unit,
    onMore: () -> Unit,
    onRetry: () -> Unit,
    restore: String?,
    artwork: (Artwork, Int, Int) -> String? = { _, _, _ -> null },
    groupSize: suspend (Title) -> Int? = { null },
    countsRevision: Int = 0,
    refresh: ButtonAction = ButtonAction("Refresh library", {}, PlayerIcons.Refresh, iconOnly = true),
    playback: List<ButtonAction> = emptyList(),
    onApply: (LibraryQuery) -> Unit = {},
    onHold: (Title) -> Unit = {},
    choices: suspend (LibrarySection, LibraryFilter) -> List<LibraryChoice> = { _, _ -> emptyList() },
    servers: ServerFilter? = null,
    list: Boolean = false,
    onList: (Boolean) -> Unit = {},
    pins: LibraryPins? = null,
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
    // Play or Shuffle, when the viewer last chose one of those. A queue that ends comes back to it.
    var playedFrom by rememberSaveable { mutableStateOf<Int?>(null) }
    val returnTo = remember { playedFrom.takeIf { it in playback.indices } }
    CatalogFrame(
        destinations,
        selected,
        onSelect,
        bitmap,
        servers = servers,
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // The icons move to a second line when a narrow screen can’t fit them beside the names.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (!touch() || state !is LibraryState.Browse) {
                    PlayerText("Library", Modifier.weight(1f), style = PlayerTheme.type.headline, maxLines = 1)
                }
                if (state is LibraryState.Browse &&
                    state.section.kind != SectionKind.Collections && state.section.kind != SectionKind.Playlists
                ) {
                    val section = state.section
                    key(section.id) { LibraryControls(state.query, { choices(section, it) }, onApply) }
                }
                if (state is LibraryState.Browse) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        playback.forEachIndexed { index, action ->
                            val focus = remember { FocusRequester() }
                            PlayerButton(
                                action,
                                Modifier.focusRequester(focus).onFocusChanged { if (it.isFocused) playedFrom = index },
                            )
                            if (index == returnTo) LaunchedEffect(Unit) { focus.requestFocus() }
                        }
                        if (!touch() && state.page is LibraryState.Page.Titles) {
                            val icon = if (list) PlayerIcons.Grid else PlayerIcons.List
                            PlayerButton(
                                ButtonAction(icon.name, { onList(!list) }, icon, iconOnly = true, cue = Cue.Tap),
                            )
                        }
                        if (pins != null && state.query.filterCount > 0) {
                            val view = LibraryView(state.section, state.query)
                            val on = pins.isOnHome(view)
                            val name = if (on) "Unpin from Home" else "Pin to Home"
                            val icon = if (on) PlayerIcons.Pin else PlayerIcons.PinOutline
                            PlayerButton(
                                ButtonAction(name, { pins.toggle(view) }, icon, iconOnly = true, cue = Cue.Tap),
                            )
                        }
                        PlayerButton(refresh)
                    }
                }
            }
            when (state) {
                LibraryState.Loading -> {
                    Loading(Modifier.padding(top = 16.dp))
                }

                LibraryState.NoLibraries -> {
                    CatalogMessage("No movie or TV libraries on this server.")
                }

                LibraryState.Error -> {
                    CatalogMessage("Can’t reach the server.", retry = onRetry)
                }

                is LibraryState.Browse -> {
                    val initial = remember { FocusRequester() }
                    val sectionIndex = state.sections.indexOf(state.section)
                    val restoreIndex =
                        remember(titles, restore) {
                            if (restore == null ||
                                returnTo != null
                            ) {
                                -1
                            } else {
                                titles.indexOfFirst { it.cardId == restore }
                            }
                        }
                    val restoreId = titles.getOrNull(restoreIndex)?.cardId
                    var initialFocusSet by remember { mutableStateOf(returnTo != null) }
                    val sections = rememberLazyListState(initialFirstVisibleItemIndex = sectionIndex)
                    val page = state.page
                    val feedback = PlayerTheme.feedback
                    LazyRow(
                        state = sections,
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 5.dp),
                        modifier = Modifier.frostedEdges(sections).focusGroup(),
                    ) {
                        items(state.sections, key = { it.id }) { section ->
                            val chosen = section == state.section
                            val reveal = remember { BringIntoViewRequester() }
                            var size by remember { mutableStateOf(IntSize.Zero) }
                            FilterChip(
                                section.name,
                                selected = chosen,
                                onClick = { onSection(section) },
                                modifier =
                                    (if (chosen) Modifier.focusRequester(initial) else Modifier)
                                        .bringIntoViewRequester(reveal)
                                        .onSizeChanged { size = it },
                            )
                            if (chosen) {
                                LaunchedEffect(Unit) {
                                    if (restoreId == null && !initialFocusSet) initialFocusSet = initial.requestFocus()
                                }
                                // A tap on a name at the edge shows the rest of it, once its tick has made it wider.
                                if (touch()) LaunchedEffect(size) { reveal.bringIntoView() }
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
                                // The title the viewer was on keeps its focus when the view changes.
                                var shownAsList by remember { mutableStateOf(list) }
                                LaunchedEffect(list) {
                                    if (shownAsList == list) return@LaunchedEffect
                                    shownAsList = list
                                    val index = focusedIndex.takeIf { it >= 0 } ?: return@LaunchedEffect
                                    grid.scrollToItem(index)
                                    withFrameNanos {}
                                    posters[index]?.requestFocus()
                                }
                                CatalogGrid(grid, horizontalPadding = 10.dp, list = list) { rows ->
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
                                            rowPoster = if (list) listPoster else 75.dp,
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
                                            onClick = {
                                                playedFrom = null
                                                onOpenTitle(item)
                                            },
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
