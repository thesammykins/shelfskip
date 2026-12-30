package com.sammykins.player.feature.home

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import com.sammykins.player.jellyfin.JellyfinChannelId
import com.sammykins.player.model.Hub
import com.sammykins.player.model.LibraryChoice
import com.sammykins.player.model.LibraryFilter
import com.sammykins.player.model.LibraryQuery
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.LibrarySort
import com.sammykins.player.model.LibraryView
import com.sammykins.player.model.LiveChannel
import com.sammykins.player.model.SectionKind
import com.sammykins.player.model.Title
import com.sammykins.player.plex.PlexChannelId
import org.json.JSONArray
import org.json.JSONObject

internal const val CONTINUE_WATCHING = "continueWatching"
internal const val NEXT_UP = "nextUp"
internal const val SUGGESTED = "suggested"
internal const val WATCHLIST = "account.watchlist"
internal const val LIVE_TV = "live.channels"

/** Shelves that come after a server's own, in this order. */
internal val trailing = listOf(SUGGESTED, WATCHLIST)
private const val MAX_REMOVED = 100
internal val limits = listOf(5, 10, 15, 20, null)

/** What a Jellyfin library puts on Home. Plex servers choose this for their own shelves. */
internal enum class ShelfOrder(
    val label: String,
    val query: LibraryQuery,
) {
    Added("Recently added", LibraryQuery(LibrarySort.Added)),
    Released("Recently released", LibraryQuery(LibrarySort.Released)),
    Unwatched("Unwatched", LibraryQuery(LibrarySort.Added, unwatched = true)),
    Title("A–Z", LibraryQuery(LibrarySort.Title)),
}

internal data class Shelf(
    val id: String,
    val visible: Boolean = true,
    val wide: Boolean = id == CONTINUE_WATCHING || id == NEXT_UP || id == LIVE_TV,
    val limit: Int? = null,
    val order: ShelfOrder = ShelfOrder.Added,
)

/** Names a channel in saved layouts. It carries the viewer and server, so it never matches another login's channel. */
internal val LiveChannel<*>.key: String
    get() =
        when (val id = id) {
            is PlexChannelId -> "${id.storageId}/${id.dvr}/${id.key}"
            is JellyfinChannelId -> "${id.storageId}/${id.id}"
            else -> error("Unknown channel")
        }

/** Section IDs repeat across Plex servers. A bare one is [server]'s. */
fun LibrarySection.from(server: String): LibrarySection = if (':' in id) this else copy(id = "$server:$id")

internal data class HomeLayout(
    val menu: Boolean = false,
    val shelves: Map<String, Shelf> = emptyMap(),
    val order: List<String> = emptyList(),
    val livePinned: Boolean = false,
    /** Each [LiveChannel.key] on Home, in the order they were added. A missing channel keeps its place. */
    val channels: List<String> = emptyList(),
    /**
     * Cards the viewer took off Continue Watching, with when each was last viewed. Jellyfin has no way to remove one,
     * so this is what hides it. Viewing it again anywhere makes it newer than this and brings it back.
     */
    val removed: Map<String, Long> = emptyMap(),
    /** Library views the viewer pinned, each a shelf under its [LibraryView.id]. */
    val views: List<LibraryView> = emptyList(),
    /** Libraries the viewer keeps on the menu, in menu order. */
    val libraries: List<LibrarySection> = emptyList(),
) {
    fun shelf(id: String) = shelves[id] ?: Shelf(id)

    // Only an explicit move overrides Plex order. New rows go before the trailing shelves.
    fun ordered(ids: Collection<String>): List<String> {
        if (order.isEmpty()) return ids.toList()
        val known = order.filter { it in ids }.toMutableList()
        for (id in ids - order.toSet()) {
            known.add(known.indexOfLast { trailing.indexOf(it) <= trailing.indexOf(id) } + 1, id)
        }
        return known
    }

    /** A shelf that is missing from [ids], such as during an outage, keeps its place. */
    fun arranged(ids: List<String>): HomeLayout {
        val next = ids.iterator()
        val kept = order.map { if (it in ids) next.next() else it }
        return copy(order = kept + next.asSequence())
    }

    fun toggled(channel: String): HomeLayout {
        if (channel in channels) return copy(channels = channels - channel)
        return copy(channels = channels + channel, order = placed(LIVE_TV), shelves = shelves - LIVE_TV)
    }

    fun toggled(view: LibraryView): HomeLayout {
        val rest = views.filterNot { it.id == view.id }
        if (rest.size < views.size) return copy(views = rest, order = order - view.id, shelves = shelves - view.id)
        return copy(views = views + view, order = placed(view.id))
    }

    /**
     * [view] as its pin is saved, naming the [server] it was seen on. Older pins have a bare section ID, which belongs
     * to [owner], the server this layout is for.
     */
    fun saved(
        view: LibraryView,
        server: String,
        owner: String,
    ): LibraryView {
        val full = view.copy(section = view.section.from(server))
        return views.find { it.copy(section = it.section.from(owner)).id == full.id } ?: full
    }

    fun saved(
        library: LibrarySection,
        server: String,
        owner: String,
    ): LibrarySection {
        val full = library.from(server)
        return libraries.find { it.from(owner).id == full.id } ?: full
    }

    fun toggled(library: LibrarySection): HomeLayout {
        val rest = libraries.filterNot { it.id == library.id }
        return copy(libraries = if (rest.size < libraries.size) rest else rest + library)
    }

    /** Swaps a library on the menu with the one above it. */
    fun raised(id: String): HomeLayout {
        val index = libraries.indexOfFirst { it.id == id }
        if (index < 1) return this
        return copy(libraries = libraries.toMutableList().apply { add(index - 1, removeAt(index)) })
    }

    // An order arranged before this shelf existed would put it last. A hidden shelf shows again.
    private fun placed(id: String) =
        if (order.isEmpty() || id in order) {
            order
        } else {
            order.toMutableList().apply { add(indexOf(CONTINUE_WATCHING) + 1, id) }
        }

    /** What the Home shelves editor resets to. Pins, channels and removed cards aren't the arrangement. */
    fun cleared() =
        HomeLayout(
            livePinned = livePinned,
            channels = channels,
            removed = removed,
            views = views,
            libraries = libraries,
        )

    fun without(title: Title): HomeLayout {
        // The oldest go first. By then they have long left the server's own list.
        val next = removed - title.cardId + (title.cardId to (title.lastViewedAtMs ?: 0))
        return copy(removed = next.entries.drop((next.size - MAX_REMOVED).coerceAtLeast(0)).associate { it.toPair() })
    }

    fun with(title: Title) = copy(removed = removed - title.cardId)

    /** A removed card comes back once the title is watched again. */
    fun keeps(title: Title) = (title.lastViewedAtMs ?: 0) > (removed[title.cardId] ?: -1)

    /** [hubs] less the cards taken off Continue Watching, and less that shelf when none are left. */
    fun kept(hubs: List<Hub>): List<Hub> {
        if (removed.isEmpty()) return hubs
        return hubs.mapNotNull { hub ->
            if (hub.id != CONTINUE_WATCHING) return@mapNotNull hub
            val titles = hub.titles.filter(::keeps)
            hub.copy(titles = titles).takeIf { titles.isNotEmpty() }
        }
    }

    fun display(hubs: List<Hub>): List<Hub> {
        if (order.isEmpty() && shelves.isEmpty()) return hubs
        val byId = hubs.associateBy { it.id }
        return ordered(byId.keys).mapNotNull { id ->
            val hub = byId.getValue(id)
            val settings = shelf(id)
            if (!settings.visible) return@mapNotNull null
            val limit = settings.limit ?: return@mapNotNull hub
            // Suggestions are picked on this device, so no server page holds the rest of them.
            val more = hub.more || (hub.id != SUGGESTED && hub.titles.size > limit)
            hub.copy(titles = hub.titles.take(limit), more = more)
        }
    }

    fun encode(): String =
        JSONObject()
            .put("menu", menu)
            .put("order", JSONArray(order))
            .put("livePinned", livePinned)
            .put("channels", JSONArray(channels))
            .put("removed", JSONObject(removed))
            .put("views", JSONArray(views.map { it.encode() }))
            .put("libraries", JSONArray(libraries.map { it.encode() }))
            .put(
                "shelves",
                JSONArray(
                    shelves.values.map {
                        JSONObject()
                            .put("id", it.id)
                            .put("visible", it.visible)
                            .put("wide", it.wide)
                            .put("limit", it.limit)
                            .put("order", it.order.name)
                    },
                ),
            ).toString()

    companion object {
        fun read(value: String?): HomeLayout {
            if (value == null) return HomeLayout()
            return runCatching {
                val data = JSONObject(value)
                val order = data.getJSONArray("order")
                val rows = data.getJSONArray("shelves")
                // Layouts saved before Live TV joined the menu have neither of its fields.
                val channels = data.optJSONArray("channels") ?: JSONArray()
                val removed = data.optJSONObject("removed") ?: JSONObject()
                val views = data.optJSONArray("views") ?: JSONArray()
                val libraries = data.optJSONArray("libraries") ?: JSONArray()
                HomeLayout(
                    menu = data.getBoolean("menu"),
                    order = List(order.length(), order::getString).distinct(),
                    shelves =
                        List(rows.length()) { index ->
                            val row = rows.getJSONObject(index)
                            Shelf(
                                row.getString("id"),
                                row.getBoolean("visible"),
                                row.getBoolean("wide"),
                                row.optInt("limit").takeIf(limits::contains),
                                // Layouts saved before libraries had a choice of order have none.
                                ShelfOrder.entries.find { it.name == row.optString("order") } ?: ShelfOrder.Added,
                            )
                        }.associateBy(Shelf::id),
                    livePinned = data.optBoolean("livePinned"),
                    channels = List(channels.length(), channels::getString).distinct(),
                    removed = removed.keys().asSequence().associate { "$it" to removed.getLong("$it") },
                    // One this version can't read is left out, and the rest of the layout stays.
                    views =
                        List(views.length()) { runCatching { readView(views.getJSONObject(it)) }.getOrNull() }
                            .filterNotNull()
                            .distinctBy { it.id },
                    libraries =
                        List(libraries.length()) {
                            runCatching { readSection(libraries.getJSONObject(it)) }.getOrNull()
                        }.filterNotNull().distinctBy { it.id },
                )
            }.getOrDefault(HomeLayout())
        }
    }
}

private fun LibrarySection.encode() =
    JSONObject()
        .put("section", id)
        .put("name", name)
        .put("kind", kind.name)

private fun readSection(row: JSONObject) =
    LibrarySection(row.getString("section"), row.getString("name"), SectionKind.valueOf(row.getString("kind")))

private fun LibraryView.encode() =
    section
        .encode()
        .put("sort", query.sort.name)
        .put("descending", query.descending)
        .put("unwatched", query.unwatched)
        .put("hdr", query.hdr)
        .put(
            "filters",
            JSONObject(
                query.filters.entries.associate { (filter, choice) ->
                    filter.name to JSONObject().put("key", choice.key).put("label", choice.label)
                },
            ),
        )

private fun readView(row: JSONObject): LibraryView {
    val filters = row.getJSONObject("filters")
    return LibraryView(
        readSection(row),
        LibraryQuery(
            LibrarySort.valueOf(row.getString("sort")),
            row.getBoolean("descending"),
            row.getBoolean("unwatched"),
            row.getBoolean("hdr"),
            buildMap {
                for (filter in LibraryFilter.entries) {
                    val choice = filters.optJSONObject(filter.name) ?: continue
                    put(filter, LibraryChoice(choice.getString("key"), choice.getString("label")))
                }
            },
        ),
    )
}

class HomePreferences internal constructor(
    initial: HomeLayout,
    /** The viewer and server this layout belongs to. */
    internal val storageId: String = "",
    private val save: (HomeLayout) -> Unit,
) {
    internal var layout by mutableStateOf(initial)
        private set
    val showWatchlist get() = layout.menu
    val liveTvPinned get() = layout.livePinned

    fun toggleLiveTvPin() = update(layout.copy(livePinned = !layout.livePinned))

    fun isOnHome(channel: LiveChannel<*>) = channel.key in layout.channels

    fun toggleOnHome(channel: LiveChannel<*>) = update(layout.toggled(channel.key))

    fun isOnHome(view: LibraryView) = layout.views.any { it.id == view.id }

    fun toggleOnHome(view: LibraryView) = update(layout.toggled(view))

    /** The libraries on the menu, between Home and Library. */
    val libraries: List<LibrarySection> get() = layout.libraries

    fun isOnMenu(library: LibrarySection) = libraries.any { it.id == library.id }

    fun toggleOnMenu(library: LibrarySection) = update(layout.toggled(library))

    /** [view] as its pin is saved when Library shows only [server]. */
    fun saved(
        view: LibraryView,
        server: String,
    ) = layout.saved(view, server, storageId)

    fun saved(
        library: LibrarySection,
        server: String,
    ) = layout.saved(library, server, storageId)

    fun moveUp(library: LibrarySection) = update(layout.raised(library.id))

    /** The cards taken off Continue Watching on this device. */
    val removed: Set<String> get() = layout.removed.keys

    fun keeps(title: Title) = layout.keeps(title)

    /** Each shelf's name for the editor. A pinned view is there from the moment it is pinned until it isn't. */
    internal val names: Map<String, String>
        get() =
            shelfNames.filterKeys { !it.startsWith(LibraryView.PREFIX) } +
                layout.views.associate { it.id to it.section.name }

    private var shelfNames by mutableStateOf(emptyMap<String, String>())

    init {
        discover(emptyList())
    }

    internal fun discover(hubs: List<Hub>) {
        shelfNames =
            buildMap {
                put(CONTINUE_WATCHING, "Continue Watching")
                hubs.forEach { put(it.id, it.name) }
                // Neither is read while it is hidden, and the editor has to offer it back.
                put(SUGGESTED, "Suggested for you")
                put(WATCHLIST, "Watchlist")
            }
    }

    internal fun update(next: HomeLayout) {
        layout = next
        save(next)
    }
}

@Composable
fun rememberHomePreferences(storageId: String): HomePreferences {
    val context = LocalContext.current
    val store = remember(context) { context.getSharedPreferences("home-layout", Context.MODE_PRIVATE) }
    return remember(store, storageId) {
        val initial = if (storageId.isEmpty()) HomeLayout() else HomeLayout.read(store.getString(storageId, null))
        HomePreferences(initial, storageId) { layout -> store.edit { putString(storageId, layout.encode()) } }
    }
}
