package com.sammykins.player.feature.home

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import com.sammykins.player.model.Hub
import com.sammykins.player.model.LibraryQuery
import com.sammykins.player.model.LibrarySort
import org.json.JSONArray
import org.json.JSONObject

internal const val CONTINUE_WATCHING = "continueWatching"
internal const val NEXT_UP = "nextUp"
internal const val WATCHLIST = "account.watchlist"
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
    val wide: Boolean = id == CONTINUE_WATCHING || id == NEXT_UP,
    val limit: Int? = null,
    val order: ShelfOrder = ShelfOrder.Added,
)

internal data class HomeLayout(
    val menu: Boolean = false,
    val shelves: Map<String, Shelf> = emptyMap(),
    val order: List<String> = emptyList(),
) {
    fun shelf(id: String) = shelves[id] ?: Shelf(id)

    // Only an explicit move overrides Plex order. New rows precede the trailing Watchlist.
    fun ordered(ids: Collection<String>): List<String> {
        if (order.isEmpty()) return ids.toList()
        val known = order.filter { it in ids }.toMutableList()
        val insert = if (known.lastOrNull() == WATCHLIST) known.lastIndex else known.size
        known.addAll(insert, ids - order.toSet())
        return known
    }

    /** A shelf that is missing from [ids], such as during an outage, keeps its place. */
    fun arranged(ids: List<String>): HomeLayout {
        val next = ids.iterator()
        val kept = order.map { if (it in ids) next.next() else it }
        return copy(order = kept + next.asSequence())
    }

    fun display(hubs: List<Hub>): List<Hub> {
        if (order.isEmpty() && shelves.isEmpty()) return hubs
        val byId = hubs.associateBy { it.id }
        return ordered(byId.keys).mapNotNull { id ->
            val hub = byId.getValue(id)
            val settings = shelf(id)
            if (!settings.visible) return@mapNotNull null
            val limit = settings.limit ?: return@mapNotNull hub
            hub.copy(titles = hub.titles.take(limit), more = hub.more || hub.titles.size > limit)
        }
    }

    fun encode(): String =
        JSONObject()
            .put("menu", menu)
            .put("order", JSONArray(order))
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
                )
            }.getOrDefault(HomeLayout())
        }
    }
}

class HomePreferences internal constructor(
    initial: HomeLayout,
    private val save: (HomeLayout) -> Unit,
) {
    internal var layout by mutableStateOf(initial)
        private set
    val showWatchlist get() = layout.menu

    internal var names by mutableStateOf(mapOf(CONTINUE_WATCHING to "Continue Watching", WATCHLIST to "Watchlist"))
        private set

    internal fun discover(hubs: List<Hub>) {
        names =
            buildMap {
                put(CONTINUE_WATCHING, "Continue Watching")
                hubs.forEach { put(it.id, it.name) }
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
        HomePreferences(initial) { layout -> store.edit { putString(storageId, layout.encode()) } }
    }
}
