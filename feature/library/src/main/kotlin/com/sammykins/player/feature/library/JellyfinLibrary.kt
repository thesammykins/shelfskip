package com.sammykins.player.feature.library

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.KeepFresh
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.refreshAction
import com.sammykins.player.feature.library.LibraryState.Browse
import com.sammykins.player.feature.library.LibraryState.More
import com.sammykins.player.feature.library.LibraryState.Page
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinError
import com.sammykins.player.jellyfin.LARGE_PAGE
import com.sammykins.player.jellyfin.LIBRARY_PAGE
import com.sammykins.player.jellyfin.LibraryListing
import com.sammykins.player.jellyfin.browseSections
import com.sammykins.player.jellyfin.groupSize
import com.sammykins.player.jellyfin.libraryChoices
import com.sammykins.player.jellyfin.watchSeasons
import com.sammykins.player.model.Destination
import com.sammykins.player.model.LibraryQuery
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.Title
import com.sammykins.player.model.destination
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource

internal fun Context.libraryPreferences(server: Jellyfin): SharedPreferences =
    getSharedPreferences("library-${server.storageId}", Context.MODE_PRIVATE)

internal class JellyfinLibraryModel(
    private val server: Jellyfin,
    context: Context,
) : ViewModel() {
    private val preferences = context.libraryPreferences(server)
    var list by mutableStateOf(preferences.list)
        private set
    var state by mutableStateOf<LibraryState>(LibraryState.Loading)
        private set
    var restore: String? = null
    val sizes = GroupSizes(server::groupSize)
    private var request: Job? = null
    private var fetchAhead = FetchAhead()
    private lateinit var listing: LibraryListing
    private var lastPage = 0
    private var viewport: Pair<Int, Int>? = null

    fun refresh(): Job {
        val previous = state as? Browse
        request?.cancel()
        if (previous == null) state = LibraryState.Loading
        return viewModelScope
            .launch {
                val sections =
                    try {
                        withContext(Dispatchers.IO) { server.browseSections() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val kept = previous?.takeUnless { e.refused }
                        state = kept?.copy(page = kept.page.settled) ?: LibraryState.Error
                        return@launch
                    }
                when {
                    sections.isEmpty() -> {
                        state = LibraryState.NoLibraries
                    }

                    else -> {
                        val id = previous?.section?.id ?: preferences.all["lastSection"]
                        val section = sections.find { it.id == id } ?: sections.first()
                        val same = previous?.takeIf { it.section == section }
                        if (same == null) restore = null
                        val query = preferences.query(section.id)
                        val browse = Browse(sections, section, same?.page ?: Page.Loading, query)
                        load(browse, through = if (same == null) 0 else lastPage)
                    }
                }
            }.also { request = it }
    }

    /** Follows what other devices watch. A read already under way, such as the next page, comes first. */
    fun check() {
        if (request?.isActive != true) refresh()
    }

    fun showAsList(on: Boolean) {
        list = on
        preferences.list = on
    }

    /** Details can choose another library while this page waits behind it. */
    fun follow() {
        val last = preferences.all["lastSection"]
        (state as? Browse)?.sections?.find { it.id == last }?.let(::select)
    }

    fun select(section: LibrarySection) {
        val browse = state as? Browse ?: return
        if (section == browse.section || section !in browse.sections) return
        preferences.edit { putString("lastSection", section.id) }
        open(browse.copy(section = section, query = preferences.query(section.id)))
    }

    fun applyQuery(query: LibraryQuery) {
        val browse = state as? Browse ?: return
        if (browse.query == query) return
        preferences.save(browse.section.id, query)
        open(browse.copy(query = query))
    }

    private fun open(browse: Browse) {
        request?.cancel()
        restore = null
        viewport = null
        request = viewModelScope.launch { load(browse.copy(page = Page.Loading)) }
    }

    suspend fun queue(shuffle: Boolean): List<Title> {
        val browse = state as? Browse ?: return emptyList()
        return withContext(Dispatchers.IO) { LibraryListing(server, browse.section, browse.query).queue(shuffle) }
    }

    fun onViewport(
        last: Int,
        columns: Int,
    ) {
        viewport = last to columns
        val page = (state as? Browse)?.page as? Page.Titles ?: return
        // A refresh can't load more yet. It asks again once it has finished.
        if (request?.isActive == true) return
        if (page.more is More.Available && fetchAhead.approaching(last, columns, page.items.lastIndex)) more()
    }

    fun more() {
        if (request?.isActive == true) return
        val browse = state as? Browse ?: return
        if (browse.page == Page.Error) {
            open(browse)
            return
        }
        val page = browse.page as? Page.Titles ?: return
        val offset =
            when (val more = page.more) {
                is More.Available -> more.offset
                is More.Error -> more.offset
                else -> return
            }
        request = viewModelScope.launch { load(browse, offset) }
    }

    private suspend fun load(
        browse: Browse,
        start: Int = 0,
        through: Int = 0,
    ) {
        val previous = (browse.page as? Page.Titles).takeIf { start > 0 }
        if (start == 0) {
            sizes.clear()
            fetchAhead = FetchAhead()
            listing = LibraryListing(server, browse.section, browse.query)
            lastPage = through
        }
        val shown = previous?.copy(more = More.Loading(start)) ?: browse.page
        state = browse.copy(page = shown)
        val current = listing
        val started = TimeSource.Monotonic.markNow()
        var offset = start
        val page =
            try {
                withContext(Dispatchers.IO) {
                    // A watched change can reorder or remove a title on any page, not just the one we left.
                    val titles = previous?.items.orEmpty().toMutableList()
                    // [through] starts the last page loaded before, so read that page too.
                    val size = { from: Int -> (through + LIBRARY_PAGE - from).coerceIn(LIBRARY_PAGE, LARGE_PAGE) }
                    var result = current.page(offset, limit = size(offset))
                    titles.addAll(result.titles)
                    while ((result.nextIndex ?: Int.MAX_VALUE) <= through) {
                        ensureActive()
                        offset = requireNotNull(result.nextIndex)
                        result = current.page(offset, limit = size(offset))
                        titles.addAll(result.titles)
                    }
                    if (titles.isEmpty()) {
                        Page.Empty
                    } else {
                        Page.Titles(
                            titles.distinctBy { it.id },
                            result.nextIndex?.let { More.Available(it) } ?: More.End,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.refused) Page.Error else shown.settled
            }
        if (page is Page.Titles && page.more !is More.Error) {
            fetchAhead.loaded(started.elapsedNow())
            lastPage = maxOf(offset, through)
        }
        state = browse.copy(page = page)
        if (start == 0) {
            request = null
            viewport?.let { (last, columns) -> onViewport(last, columns) }
        }
    }
}

private val Exception.refused get() = this is JellyfinError && status in 400..499

/** What stays on screen once a read has failed or stopped. */
private val Page.settled: Page get() =
    when {
        this == Page.Loading -> Page.Error
        this is Page.Titles && more is More.Loading -> copy(more = More.Error(more.offset))
        else -> this
    }

@Composable
fun JellyfinLibrary(
    server: Jellyfin,
    destinations: List<NavDestination>,
    onSelect: (Int) -> Unit,
    open: (Destination) -> Unit,
    playbackRevision: Int,
    playTitles: PlayTitles? = null,
    pins: LibraryPins? = null,
    /** The library opened from the menu. */
    library: String? = null,
    paired: PairedShelf? = null,
    /** The viewer's SyncPlay group, shown beside the library names. */
    group: ButtonAction? = null,
    onWatchChange: suspend (Title, Boolean) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val model = viewModel(key = server.storageId) { JellyfinLibraryModel(server, context) }
    KeepFresh(model, playbackRevision, every = 5.minutes) { again ->
        if (again) {
            model.check()
        } else {
            model.follow()
            model.refresh()
        }
    }
    val restore = remember(model) { model.restore }
    var held by remember(model) { mutableStateOf<Title?>(null) }
    held?.let { LibraryWatched(server::watchSeasons, it, onWatchChange) { held = null } }
    val merged =
        pairedPage(
            paired,
            model.state,
            { art, width, height -> server.artworkUrl(art, width, height).toString() },
        ) { section, pair -> section.id == pair.jellyfin.id }
    LibraryScreen(
        merged?.state ?: model.state,
        destinations,
        1,
        onSelect,
        model::select,
        model::onViewport,
        model::more,
        { model.refresh() },
        restore,
        merged?.artwork ?: { art, w, h -> server.artworkUrl(art, w, h).toString() },
        groupSize = { model.sizes.get(it.id) },
        countsRevision = model.sizes.revision,
        refresh = refreshAction("library") { model.refresh().join() },
        playback =
            if (merged != null) {
                emptyList()
            } else {
                playTitles?.actions(model.state, model::queue).orEmpty()
            },
        onApply = model::applyQuery,
        onHold = { held = it },
        holds = merged == null,
        group = group,
        source = merged?.source,
        away = merged?.away,
        list = model.list,
        onList = model::showAsList,
        pins = pins,
        library = library,
        choices = { section, filter -> withContext(Dispatchers.IO) { server.libraryChoices(section, filter) } },
    ) { title ->
        if (merged != null) {
            model.restore = title.cardId
            merged.open(title)
            return@LibraryScreen
        }
        title.destination?.let {
            model.restore = title.id
            open(it)
        }
    }
}
