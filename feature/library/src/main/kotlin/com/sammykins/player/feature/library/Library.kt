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
import androidx.compose.ui.platform.LocalDensity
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
import com.sammykins.player.core.designsystem.ActionMenu
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CatalogFrame
import com.sammykins.player.core.designsystem.CatalogGrid
import com.sammykins.player.core.designsystem.CatalogLoading
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.CatalogPoster
import com.sammykins.player.core.designsystem.CatalogStatus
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
import com.sammykins.player.core.designsystem.bleed
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.holdMenu
import com.sammykins.player.core.designsystem.listPoster
import com.sammykins.player.core.designsystem.menuHoldsLibraries
import com.sammykins.player.core.designsystem.refreshAction
import com.sammykins.player.core.designsystem.rememberGridSlide
import com.sammykins.player.core.designsystem.slides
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
import com.sammykins.player.plex.LibraryPage
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.plex.PlexShelf
import com.sammykins.player.plex.PlexSource
import com.sammykins.player.plex.ShelfLibrary
import com.sammykins.player.plex.ShelfPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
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

/** How long a page waits for the other servers once one has answered. */
private val GRACE = 300.milliseconds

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

    // Reads of one server's libraries, and of its first titles. A slow one never holds up the rest.
    private var listing: Job? = null
    private val arrivals = mutableListOf<Job>()
    private var loadedPage: ShelfPage? = null
    private var lastVisible = 0
    private var fetchAhead = FetchAhead()
    val sizes = GroupSizes(server::collectionSize)
    private val revisions = mutableMapOf<PlexSource, Long>()
    private var loadedAt = System.nanoTime()

    suspend fun check(manual: Boolean = false) {
        val before = mutableState.value as? LibraryState.Browse ?: return
        if (manual) server.scanLibrary(before.section)
        val seen = revisions.toMap()
        val sections =
            withContext(Dispatchers.IO) {
                if (!manual) {
                    server.sections()
                    if (seen.all { (source, revision) -> source.server.libraryRevision == revision } &&
                        System.nanoTime() - loadedAt < 300_000_000_000L
                    ) {
                        return@withContext null
                    }
                }
                server.browseSections(patient = true)
            } ?: return
        val current = mutableState.value as? LibraryState.Browse ?: return
        if (current.section != before.section) return
        reload(current, sections)
        if (manual) request?.join()
    }

    private fun reload(
        current: LibraryState.Browse,
        sections: List<LibrarySection>,
    ) {
        sizes.clear()
        val section = sections.firstOrNull { it.id == current.section.id }
        when {
            sections.isEmpty() -> {
                stop()
                mutableState.value = LibraryState.NoLibraries
            }

            section == null -> {
                open(sections, sections.first())
            }

            else -> {
                loadPage(current.copy(sections = sections, section = section), 0, refresh = true)
            }
        }
    }

    /** Keeps the page through a server coming back, moving or dropping out. */
    fun connect(shelf: PlexShelf) {
        val before = server.sources
        // With nothing to connect to, the shelf shows its own status over this page.
        if (shelf.sources == before || shelf.sources.isEmpty()) return
        val added = shelf.sources - before.toSet()
        val lost = before - shelf.sources.toSet()
        server.connect(shelf)
        revisions.keys.removeAll(lost.toSet())
        val current = mutableState.value as? LibraryState.Browse ?: return loadSections()
        val moved = lost.any { old -> added.any { it.server.storageId == old.server.storageId } }
        if (moved) {
            // The titles on screen are still that server's, so leave them until it has answered.
            listing?.cancel()
            listing =
                viewModelScope.launch {
                    val sections = attempt { server.browseSections(patient = true) } ?: return@launch
                    (mutableState.value as? LibraryState.Browse)?.let { reload(it, sections) }
                }
            return
        }
        if (lost.isNotEmpty()) drop(current)
        added.forEach { source ->
            viewModelScope.launch { if (attempt { server.browse(source) } == true) listed(source) }
        }
    }

    private fun drop(current: LibraryState.Browse) {
        val sections = server.visibleSections()
        val section = sections.firstOrNull { it.id == current.section.id }
        val page = loadedPage?.within(server.sources)
        when {
            sections.isEmpty() -> loadSections()
            section == null -> open(sections, sections.first())
            page == null -> mutableState.value = current.copy(sections = sections)
            page.sources.isEmpty() -> open(sections, section)
            page !== loadedPage -> show(current.copy(sections = sections), page)
        }
    }

    /** Null when no server answered. */
    private suspend fun <T : Any> attempt(read: suspend () -> T?): T? =
        try {
            withContext(Dispatchers.IO) { read() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private fun stop() {
        request?.cancel()
        arrivals.forEach(Job::cancel)
        arrivals.clear()
    }

    init {
        loadSections()
        viewModelScope.launch {
            server.viewingProgressChanges.collect {
                val current = mutableState.value as? LibraryState.Browse ?: return@collect
                val watched = current.section.kind == SectionKind.Movies || current.section.kind == SectionKind.Shows
                if (watched && current.page !is LibraryState.Page.Loading) {
                    loadPage(current, 0, refresh = true)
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
        server.section(preferences.all["lastSection"] as? String)?.let(::select)
    }

    fun loadSections() {
        stop()
        listing?.cancel()
        mutableState.value = LibraryState.Loading
        listing =
            viewModelScope.launch {
                val reads = server.sources.associateWith { async { attempt { server.browse(it).takeIf { it } } } }
                val ready = reads.settled()
                val sections = server.visibleSections()
                when {
                    ready.isEmpty() -> {
                        mutableState.value = LibraryState.Error
                    }

                    sections.isEmpty() && reads.values.all { it.isCompleted } -> {
                        mutableState.value = LibraryState.NoLibraries
                    }

                    sections.isNotEmpty() -> {
                        openLast(sections)
                    }
                }
                val late = reads - ready.keys
                late.map { (source, read) -> launch { if (read.await() == true) listed(source) } }.joinAll()
                if (late.isNotEmpty() && mutableState.value == LibraryState.Loading) {
                    mutableState.value = LibraryState.NoLibraries
                }
            }
    }

    private fun arrive(read: suspend CoroutineScope.() -> Unit) {
        arrivals.removeAll(Job::isCompleted)
        arrivals += viewModelScope.launch(block = read)
    }

    private fun openLast(sections: List<LibrarySection>) {
        val last = preferences.all["lastSection"] as? String
        val section = server.section(last)?.takeIf { it in sections }
        // The menu writes a pin's ID. The library picker matches the section's own.
        if (section != null && section.id != last) preferences.edit { putString("lastSection", section.id) }
        open(sections, section ?: sections.first())
    }

    /** What has answered once one server has, and the others have had a moment. A page that opens whole never shifts. */
    private suspend fun <T : Any> Map<PlexSource, Deferred<T?>>.settled(): Map<PlexSource, T> {
        val ready = mutableMapOf<PlexSource, T>()
        val waiting = toMutableMap()

        suspend fun next() {
            val (source, value) =
                select { waiting.forEach { (source, read) -> read.onAwait { source to it } } }
            waiting -= source
            if (value != null) ready[source] = value
        }
        while (waiting.isNotEmpty() && ready.isEmpty()) next()
        withTimeoutOrNull(GRACE) { while (waiting.isNotEmpty()) next() }
        return ready
    }

    /** [source] has named its libraries after the page opened. */
    private fun listed(source: PlexSource) {
        val sections = server.visibleSections()
        val current = mutableState.value as? LibraryState.Browse
        if (current == null) {
            if (sections.isNotEmpty()) openLast(sections)
            return
        }
        mutableState.value = current.copy(sections = sections)
        if (source !in server.holders(current.section) || loadedPage?.sources?.contains(source) == true) return
        arrive {
            markRead(source)
            attempt { server.firstPage(current.section, source, current.query) }?.let { join(source, it) }
        }
    }

    private fun markRead(source: PlexSource) {
        revisions[source] = source.server.libraryRevision
    }

    /** Sorts a late server's titles in. The title the viewer is on must not disappear behind its unread ones. */
    private suspend fun join(
        source: PlexSource,
        first: LibraryPage,
    ) {
        var late = first
        while (true) {
            request?.join()
            if (source !in server.sources) return
            val current = mutableState.value as? LibraryState.Browse ?: return
            val before = loadedPage ?: ShelfPage(current.query)
            val after = before.with(source, late)
            val reached = before.titles.getOrNull(lastVisible) ?: before.titles.lastOrNull()
            if (reached == null || after.titles.any { it.cardId == reached.cardId }) {
                show(current, after)
                matchCopies(after, setOf(source))
                return
            }
            late = attempt { server.nextPage(current.section, source, late, current.query) } ?: return
        }
    }

    private fun show(
        screen: LibraryState.Browse,
        page: ShelfPage,
    ) {
        loadedPage = page
        val next = page.nextOffset
        mutableState.value =
            screen.copy(
                page =
                    if (page.titles.isEmpty() && next == null) {
                        LibraryState.Page.Empty
                    } else {
                        LibraryState.Page.Titles(
                            page.titles,
                            next?.let(LibraryState.More::Available) ?: LibraryState.More.End,
                        )
                    },
            )
    }

    /** Matching reads every title's IDs, so it never delays the grid. */
    private fun matchCopies(
        page: ShelfPage,
        sources: Set<PlexSource> = page.sources,
    ) {
        for (source in sources) {
            arrive {
                val matched = attempt { server.matchCopies(source, page) } ?: return@arrive
                val now = loadedPage?.takeIf { source in it.sources } ?: return@arrive
                val merged = now.matched(source, page, matched)
                if (merged === now) return@arrive
                loadedPage = merged
                val current = mutableState.value as? LibraryState.Browse ?: return@arrive
                val shown = current.page as? LibraryState.Page.Titles ?: return@arrive
                mutableState.value = current.copy(page = shown.copy(items = merged.titles))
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
        openPage(LibraryState.Browse(sections, section, LibraryState.Page.Loading, preferences.query(section.id)))
    }

    fun applyQuery(query: LibraryQuery) {
        val current = mutableState.value as? LibraryState.Browse ?: return
        if (query == current.query) return
        preferences.save(current.section.id, query)
        returnTo = null
        openPage(current.copy(query = query))
    }

    suspend fun queue(shuffle: Boolean): List<Title> {
        val current = mutableState.value as? LibraryState.Browse ?: return emptyList()
        return withContext(Dispatchers.IO) { server.queue(current.section, current.query, shuffle) }
    }

    fun onViewport(
        lastVisible: Int,
        columns: Int,
    ) {
        this.lastVisible = lastVisible
        val current = mutableState.value as? LibraryState.Browse ?: return
        val page = current.page as? LibraryState.Page.Titles ?: return
        if (page.more !is LibraryState.More.Available) return
        if (fetchAhead.approaching(lastVisible, columns, page.items.lastIndex)) more()
    }

    fun more() {
        val current = mutableState.value as? LibraryState.Browse ?: return
        when (val page = current.page) {
            LibraryState.Page.Error -> {
                openPage(current)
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

    private fun openPage(screen: LibraryState.Browse) {
        stop()
        loadedPage = null
        lastVisible = 0
        fetchAhead = FetchAhead()
        mutableState.value = screen.copy(page = LibraryState.Page.Loading)
        arrive {
            val started = TimeSource.Monotonic.markNow()
            val holders = server.holders(screen.section)
            revisions.clear()
            holders.forEach(::markRead)
            loadedAt = System.nanoTime()
            val reads =
                holders.associateWith {
                    async { attempt { server.firstPage(screen.section, it, screen.query) } }
                }
            val ready = reads.settled()
            val current = mutableState.value as? LibraryState.Browse ?: return@arrive
            if (ready.isEmpty()) {
                mutableState.value = current.copy(page = LibraryState.Page.Error)
                return@arrive
            }
            fetchAhead.loaded(started.elapsedNow())
            val joined = loadedPage ?: ShelfPage(screen.query)
            val page = ready.entries.fold(joined) { page, (source, titles) -> page.with(source, titles) }
            val late = reads - ready.keys
            // Another server can still have a match, so don't say there are none yet.
            if (page.titles.isEmpty() && late.isNotEmpty()) loadedPage = page else show(current, page)
            matchCopies(page)
            late.map { (source, read) -> launch { read.await()?.let { join(source, it) } } }.joinAll()
            val now = mutableState.value as? LibraryState.Browse ?: return@arrive
            if (now.page == LibraryState.Page.Loading) loadedPage?.let { show(now, it) }
        }
    }

    /** Appends the page at [offset], or with [refresh] reads again everything loaded so far. */
    private fun loadPage(
        screen: LibraryState.Browse,
        offset: Int,
        existing: List<Title> = emptyList(),
        refresh: Boolean = false,
    ) {
        if (screen.page == LibraryState.Page.Loading) return openPage(screen)
        request?.cancel()
        val previous = loadedPage.takeIf { !refresh }
        val shown = screen.page as? LibraryState.Page.Titles
        val pending = shown?.more as? LibraryState.More.Loading
        val through =
            when {
                !refresh -> 0
                pending != null -> pending.offset + 1
                else -> loadedPage?.loadedCount ?: 0
            }
        // Only what is on screen is read again. Any other server joins it afterwards, like a late one.
        val known = loadedPage?.sources?.map { it.server.storageId }.orEmpty()
        val holders = server.holders(screen.section).filterNot(server::isArriving)
        val from = holders.filter { it.server.storageId in known }.ifEmpty { holders }.toSet()
        val reading = from.associateWith { it.server.libraryRevision }
        mutableState.value =
            if (refresh) {
                screen
            } else {
                screen.copy(
                    page = LibraryState.Page.Titles(existing, LibraryState.More.Loading(offset)),
                )
            }
        request =
            viewModelScope.launch {
                val started = TimeSource.Monotonic.markNow()
                val read =
                    attempt {
                        var result =
                            server.libraryPage(
                                screen.section,
                                previous,
                                screen.query,
                                through,
                                refresh,
                                previous?.sources ?: from,
                            )
                        // Preserve every loaded row, even when a filter removes a title from an earlier page.
                        while ((result.nextOffset ?: Int.MAX_VALUE) < through) {
                            currentCoroutineContext().ensureActive()
                            result = server.libraryPage(screen.section, result, screen.query, through, refresh)
                        }
                        result
                    }
                // Servers can come and go, and name more libraries, while this one reads.
                val current = mutableState.value as? LibraryState.Browse ?: return@launch
                val page = read?.within(server.sources)?.takeIf { it.sources.isNotEmpty() }
                if (page == null) {
                    when {
                        !refresh -> {
                            mutableState.value =
                                current.copy(page = LibraryState.Page.Titles(existing, LibraryState.More.Error(offset)))
                        }

                        // A refresh replaces any in-flight append. Let the viewer request that page again.
                        pending != null -> {
                            mutableState.value =
                                current.copy(page = shown.copy(more = LibraryState.More.Available(pending.offset)))
                        }
                    }
                    return@launch
                }
                if (refresh) {
                    revisions.putAll(reading.filterKeys { it in page.sources })
                    loadedAt = System.nanoTime()
                } else {
                    // Refresh may read several pages.
                    fetchAhead.loaded(started.elapsedNow())
                }
                show(current, page)
                matchCopies(page)
                if (refresh) holders.filter { it !in from && it in server.sources }.forEach(::listed)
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
    /** The library opened from the menu. */
    library: String? = null,
    paired: PairedShelf? = null,
    onWatchChange: suspend (PlexServer, Title, Boolean) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val model =
        viewModel(key = "library:${shelf.members}") {
            LibraryViewModel(ShelfLibrary(shelf), context.libraryPreferences(shelf))
        }
    LaunchedEffect(model, shelf.sources) { model.connect(shelf) }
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
    val merged =
        pairedPage(paired, state, { art, width, height -> shelf.artwork(art, width, height) }) { section, pair ->
            model.server.isOnly(section, paired?.pairing?.plex, pair.plex.id)
        }
    LibraryScreen(
        merged?.state ?: state,
        destinations,
        selected,
        onSelect,
        model::select,
        model::onViewport,
        model::more,
        model::loadSections,
        restore,
        artwork = merged?.artwork ?: shelf::artwork,
        groupSize = { (it.kind as? TitleKind.Playlist)?.size ?: model.sizes.get(it.cardId) },
        countsRevision = model.sizes.revision,
        refresh = refreshAction("library") { model.check(manual = true) },
        playback =
            if (merged != null) {
                emptyList()
            } else {
                playTitles?.actions(state, model::queue).orEmpty()
            },
        onApply = model::applyQuery,
        onHold = { held = it },
        holds = merged == null,
        source = merged?.source,
        away = merged?.away,
        choices = model.server::libraryChoices,
        servers = servers,
        list = model.list,
        onList = model::showAsList,
        pins = pins,
        library = library,
        opens = { model.server.section(it)?.id ?: it },
    ) { title ->
        if (merged != null) {
            model.returnTo = title.cardId
            merged.open(title)
            return@LibraryScreen
        }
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
    /** Off where a title's server isn't the page's own, so a hold could act on the wrong one. */
    holds: Boolean = true,
    group: ButtonAction? = null,
    source: SourceFilter? = null,
    away: Away? = null,
    choices: suspend (LibrarySection, LibraryFilter) -> List<LibraryChoice> = { _, _ -> emptyList() },
    servers: ServerFilter? = null,
    list: Boolean = false,
    onList: (Boolean) -> Unit = {},
    pins: LibraryPins? = null,
    /** The library opened from the menu. Its item stays selected there, and its first title takes the remote. */
    library: String? = null,
    /** The section a library on the menu opens. */
    opens: (String) -> String = { it },
    onOpenTitle: (Title) -> Unit,
) {
    val open = (state as? LibraryState.Browse)?.section?.id ?: library?.let(opens)
    val place =
        if (library == null) -1 else destinations.indexOfFirst { it.library != null && it.library?.let(opens) == open }
    var entered by rememberSaveable { mutableStateOf(library == null) }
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
        if (place >= 0) place else selected,
        onSelect,
        bitmap,
        servers = servers,
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (state !is LibraryState.Browse && !touch()) {
                PlayerText("Library", style = PlayerTheme.type.headline, maxLines = 1)
            }
            var options by remember { mutableStateOf(false) }
            val optionsButton = remember { FocusRequester() }
            val controls: @Composable () -> Unit = {
                if (state is LibraryState.Browse) {
                    if (state.section.kind != SectionKind.Collections && state.section.kind != SectionKind.Playlists) {
                        val section = state.section
                        key(section.id) { LibraryControls(state.query, { choices(section, it) }, onApply, source) }
                    }
                    playback.forEachIndexed { index, action ->
                        val focus = remember { FocusRequester() }
                        PlayerButton(
                            action,
                            Modifier.focusRequester(focus).onFocusChanged { if (it.isFocused) playedFrom = index },
                        )
                        if (index == returnTo) LaunchedEffect(Unit) { focus.requestFocus() }
                    }
                    val more = ButtonAction("Library options", { options = true }, PlayerIcons.More, iconOnly = true)
                    PlayerButton(more, Modifier.focusRequester(optionsButton))
                    if (options) {
                        val choices =
                            buildList {
                                if (!touch() && state.page is LibraryState.Page.Titles) {
                                    val icon = if (list) PlayerIcons.Grid else PlayerIcons.List
                                    val name = if (list) "Show posters" else "Show as list"
                                    add(ButtonAction(name, { onList(!list) }, icon))
                                }
                                if (pins != null && state.query.filterCount == 0 && menuHoldsLibraries()) {
                                    val on = pins.isOnMenu(state.section)
                                    val name = if (on) "Remove from menu" else "Add to menu"
                                    val icon = if (on) PlayerIcons.Pin else PlayerIcons.PinOutline
                                    add(ButtonAction(name, { pins.toggleMenu(state.section) }, icon))
                                } else if (pins != null && state.query.filterCount > 0) {
                                    val view = LibraryView(state.section, state.query)
                                    val on = pins.isOnHome(view)
                                    val name = if (on) "Unpin from Home" else "Pin to Home"
                                    val icon = if (on) PlayerIcons.Pin else PlayerIcons.PinOutline
                                    add(ButtonAction(name, { pins.toggle(view) }, icon))
                                }
                                add(ButtonAction(refresh.label, refresh.onClick, refresh.icon))
                            }
                        ActionMenu("Library options", choices) {
                            options = false
                            runCatching { optionsButton.requestFocus() }
                        }
                    }
                }
            }
            when (state) {
                LibraryState.Loading -> {
                    CatalogLoading()
                }

                LibraryState.NoLibraries -> {
                    CatalogStatus("No movie or TV libraries on this server", PlayerIcons.Library)
                }

                LibraryState.Error -> {
                    CatalogStatus(
                        "Can’t reach the server",
                        PlayerIcons.Offline,
                        actions = listOf(ButtonAction("Try again", onRetry, primary = true)),
                    )
                }

                is LibraryState.Browse -> {
                    val finger = touch()
                    val initial = remember { FocusRequester() }
                    val sectionIndex = state.sections.indexOf(state.section)
                    val restoreIndex =
                        remember(titles, restore) {
                            when {
                                returnTo != null -> -1
                                restore != null -> titles.indexOfFirst { it.cardId == restore }
                                else -> if (entered || finger) -1 else titles.indices.firstOrNull() ?: -1
                            }
                        }
                    val restoreId = titles.getOrNull(restoreIndex)?.cardId
                    var initialFocusSet by remember { mutableStateOf(returnTo != null) }
                    val sections = rememberLazyListState(initialFirstVisibleItemIndex = sectionIndex)
                    val page = state.page
                    val feedback = PlayerTheme.feedback
                    val names: @Composable (Modifier) -> Unit = { place ->
                        LazyRow(
                            state = sections,
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 5.dp),
                            modifier = place.bleed(6.dp).frostedEdges(sections).focusGroup(),
                        ) {
                            items(state.sections, key = { it.id }) { section ->
                                val chosen = section == state.section
                                val reveal = remember { BringIntoViewRequester() }
                                var size by remember { mutableStateOf(IntSize.Zero) }
                                FilterChip(
                                    section.name,
                                    selected = chosen,
                                    onClick = {
                                        entered = true
                                        onSection(section)
                                    },
                                    modifier =
                                        (if (chosen) Modifier.focusRequester(initial) else Modifier)
                                            .bringIntoViewRequester(reveal)
                                            .onSizeChanged { size = it },
                                )
                                if (chosen) {
                                    LaunchedEffect(Unit) {
                                        if (restoreId == null && !initialFocusSet) {
                                            initialFocusSet = initial.requestFocus()
                                        }
                                    }
                                    // A tap on a name at the edge shows the rest of it, once its tick has made it wider.
                                    if (touch()) LaunchedEffect(size) { reveal.bringIntoView() }
                                }
                            }
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        names(Modifier.weight(1f))
                        group?.let { PlayerButton(it) }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        controls()
                    }
                    away?.let {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PlayerText(it.message, Modifier.weight(1f, fill = false))
                            PlayerButton(ButtonAction("Retry", it.retry))
                        }
                    }
                    key(servers?.selected, state.section.id, state.query) {
                        when (page) {
                            LibraryState.Page.Loading -> {
                                CatalogLoading()
                            }

                            LibraryState.Page.Empty -> {
                                if (state.query.filterCount == 0) {
                                    CatalogStatus("No titles in this library", PlayerIcons.Library)
                                } else {
                                    val clear = { onApply(LibraryQuery(state.query.sort, state.query.descending)) }
                                    CatalogStatus(
                                        "No matching titles",
                                        PlayerIcons.Search,
                                        actions = listOf(ButtonAction("Clear filters", clear, primary = true)),
                                    )
                                }
                            }

                            LibraryState.Page.Error -> {
                                CatalogStatus(
                                    "Can’t load this library",
                                    PlayerIcons.Offline,
                                    actions = listOf(ButtonAction("Try again", onMore, primary = true)),
                                )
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
                                LaunchedEffect(grid, lastPoster, onViewport, page.more is LibraryState.More.Available) {
                                    snapshotFlow {
                                        val layout = grid.layoutInfo
                                        layout.visibleItemsInfo.lastOrNull()?.let { it.index to layout.maxSpan }
                                    }.filterNotNull().collect { (index, columns) -> onViewport(index, columns) }
                                }
                                val slide = rememberGridSlide(grid, titles, Title::cardId) { focusedIndex }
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
                                CatalogGrid(grid, list = list) { rows ->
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
                                            modifier = Modifier.slides(slide, item.cardId),
                                            asRow = rows,
                                            rowPoster = if (list) listPoster else 75.dp,
                                            unwatchedEpisodes = item.episodeCounts?.unwatched,
                                            progress = item.watchProgress,
                                            watched =
                                                item.watched &&
                                                    (item.kind is TitleKind.Movie || item.kind is TitleKind.Show),
                                            subtitle =
                                                item
                                                    .caption(
                                                        when (val kind = item.kind) {
                                                            is TitleKind.Movie -> {
                                                                kind.year?.toString()
                                                            }

                                                            is TitleKind.Show -> {
                                                                kind.year?.toString()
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
                                                if (holds) {
                                                    holdMenu(item)
                                                        ?: { onHold(item) }.takeIf {
                                                            item.kind is TitleKind.Movie ||
                                                                item.kind is TitleKind.Show
                                                        }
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
                                            LaunchedEffect(Unit) {
                                                if (!restored) restored = previous.requestFocus()
                                                entered = true
                                            }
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
