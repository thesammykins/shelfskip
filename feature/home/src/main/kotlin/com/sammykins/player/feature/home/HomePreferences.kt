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
import org.json.JSONArray
import org.json.JSONObject

internal const val CONTINUE_WATCHING = "continueWatching"
internal const val WATCHLIST = "account.watchlist"
internal val limits = listOf(5, 10, 15, 20, null)

internal data class Shelf(
    val id: String,
    val visible: Boolean = true,
    val wide: Boolean = id == CONTINUE_WATCHING,
    val limit: Int? = null,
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

    fun display(hubs: List<Hub>): List<Hub> {
        if (order.isEmpty() && shelves.isEmpty()) return hubs
        val byId = hubs.associateBy { it.id }
        return ordered(byId.keys).mapNotNull { id ->
            val hub = byId.getValue(id)
            val settings = shelf(id)
            if (!settings.visible) return@mapNotNull null
            settings.limit?.let { hub.copy(titles = hub.titles.take(it)) } ?: hub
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
