package com.sammykins.player.feature.library

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ButtonGroup
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.ChoiceMenu
import com.sammykins.player.core.designsystem.ChoiceRow
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.FilterChip
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.MenuPanel
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PreferenceRow
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.model.LibraryChoice
import com.sammykins.player.model.LibraryFilter
import com.sammykins.player.model.LibraryQuery
import com.sammykins.player.model.LibrarySort
import com.sammykins.player.model.PairedProvider

internal fun SharedPreferences.query(id: String): LibraryQuery {
    val values = all
    val sort = LibrarySort.entries.find { it.name == values["$id.sort"] } ?: LibrarySort.Title
    return LibraryQuery(
        sort,
        values["$id.desc"] as? Boolean ?: (sort != LibrarySort.Title),
        values["$id.unwatched"] == true,
        values["$id.hdr"] == true,
        buildMap {
            for (filter in LibraryFilter.entries) {
                val key = values["$id.$filter"] as? String ?: continue
                val label = values["$id.$filter.label"] as? String ?: continue
                if (key.isNotBlank() && label.isNotBlank()) put(filter, LibraryChoice(key, label))
            }
        },
    )
}

internal fun SharedPreferences.save(
    id: String,
    query: LibraryQuery,
) {
    edit {
        putString("$id.sort", query.sort.name)
        putBoolean("$id.desc", query.descending)
        putBoolean("$id.unwatched", query.unwatched)
        putBoolean("$id.hdr", query.hdr)
        for (filter in LibraryFilter.entries) {
            val choice = query.filters[filter]
            putString("$id.$filter", choice?.key).putString("$id.$filter.label", choice?.label)
        }
    }
}

/** Whether this viewer browses names instead of posters. */
internal var SharedPreferences.list: Boolean
    get() = all["list"] == true
    set(value) = edit { putBoolean("list", value) }

private val LibrarySort.label: String
    get() =
        when (this) {
            LibrarySort.Title -> "Title"
            LibrarySort.Added -> "Date added"
            LibrarySort.Released -> "Release date"
            LibrarySort.Rating -> "Rating"
            LibrarySort.LastWatched -> "Last watched"
        }

private val PairedProvider?.label get() = this?.name ?: "Plex and Jellyfin"

internal val LibraryQuery.filterCount: Int get() = filters.size + listOf(hdr, unwatched).count { it }

@Composable
internal fun LibraryControls(
    query: LibraryQuery,
    choices: suspend (LibraryFilter) -> List<LibraryChoice>,
    onApply: (LibraryQuery) -> Unit,
    source: SourceFilter? = null,
) {
    var sorting by remember { mutableStateOf(false) }
    var filtering by remember { mutableStateOf(false) }
    val order = if (query.descending) "↓" else "↑"
    val count = query.filterCount + if (source?.only == null) 0 else 1
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip("${query.sort.label} $order", false, {
            sorting = true
        }, horizontalPadding = 12.dp, cue = Cue.Open, opens = true)
        FilterChip(
            if (count >
                0
            ) {
                "Filters ($count)"
            } else {
                "Filters"
            },
            count > 0,
            { filtering = true },
            horizontalPadding = 12.dp,
            cue = Cue.Open,
            opens = true,
        )
        if (sorting) {
            PlayerDialog({ sorting = false }) {
                ChoiceMenu("Sort by", LibrarySort.entries, query.sort, {
                    if (it == query.sort) "${it.label} $order" else it.label
                }) { sort ->
                    sorting = false
                    val descending = if (sort == query.sort) !query.descending else sort != LibrarySort.Title
                    onApply(query.copy(sort = sort, descending = descending))
                }
            }
        }
        if (filtering) {
            var draft by remember { mutableStateOf(query) }
            var picker by remember { mutableStateOf<LibraryFilter?>(null) }
            var only by remember { mutableStateOf(source?.only) }
            var choosingServer by remember { mutableStateOf(false) }

            fun back() {
                when {
                    choosingServer -> choosingServer = false
                    picker != null -> picker = null
                    else -> filtering = false
                }
            }
            PlayerDialog(::back) {
                val filter = picker
                if (choosingServer) {
                    ChoiceMenu("Server", listOf(null) + PairedProvider.entries, only, { it.label }) {
                        only = it
                        choosingServer = false
                    }
                } else if (filter == null) {
                    val server =
                        source?.let {
                            ServerRow(only.label, { choosingServer = true }) { only = null }
                        }
                    FilterOptions(draft, { draft = it }, { picker = it }, server) {
                        filtering = false
                        source?.select?.invoke(only)
                        onApply(draft)
                    }
                } else {
                    FilterValues(filter, draft.filters[filter], choices, ::back) { choice ->
                        val remaining = draft.filters - filter
                        val filters = if (choice == null) remaining else remaining + (filter to choice)
                        draft = draft.copy(filters = filters)
                        picker = null
                    }
                }
            }
        }
    }
}

internal class ServerRow(
    val value: String,
    val choose: () -> Unit,
    val clear: () -> Unit,
)

@Composable
internal fun FilterOptions(
    draft: LibraryQuery,
    update: (LibraryQuery) -> Unit,
    choose: (LibraryFilter) -> Unit,
    server: ServerRow? = null,
    apply: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    MenuPanel("Filters") {
        val list = rememberLazyListState()
        LazyColumn(
            Modifier.weight(1f, fill = false).frostedEdges(list, vertical = true),
            state = list,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        "Unwatched",
                        draft.unwatched,
                        { update(draft.copy(unwatched = !draft.unwatched)) },
                        Modifier.focusRequester(focus),
                    )
                    FilterChip("HDR", draft.hdr, { update(draft.copy(hdr = !draft.hdr)) })
                }
                LaunchedEffect(Unit) { focus.requestFocus() }
            }
            if (server != null) item { PreferenceRow("Server", server.value, server.choose) }
            items(LibraryFilter.entries) { filter ->
                PreferenceRow(filter.name, draft.filters[filter]?.label ?: "Any", { choose(filter) })
            }
        }
        ButtonGroup(
            listOf(
                ButtonAction("Clear", {
                    update(LibraryQuery(draft.sort, draft.descending))
                    server?.clear?.invoke()
                }),
                ButtonAction("Apply", apply, primary = true),
            ),
        )
    }
}

@Composable
private fun FilterValues(
    filter: LibraryFilter,
    selected: LibraryChoice?,
    choices: suspend (LibraryFilter) -> List<LibraryChoice>,
    back: () -> Unit,
    select: (LibraryChoice?) -> Unit,
) {
    var attempt by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    MenuPanel(filter.name) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip("Any", selected == null, { select(null) }, Modifier.focusRequester(focus))
            FilterChip("Back", false, back, cue = Cue.Back)
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
        key(attempt) {
            val load by rememberUpdatedState(choices)
            val result by produceState<Result<List<LibraryChoice>>?>(null) { value = runCatching { load(filter) } }
            val values = result?.getOrNull()
            when {
                result == null -> {
                    Loading()
                }

                values == null -> {
                    CatalogMessage("Can’t load choices.", retry = { attempt++ })
                }

                values.isEmpty() -> {
                    PlayerText("No options in this library.")
                }

                else -> {
                    val list = rememberLazyListState(values.indexOfFirst { it.key == selected?.key }.coerceAtLeast(0))
                    LazyColumn(Modifier.frostedEdges(list, vertical = true), state = list) {
                        items(values) { value ->
                            ChoiceRow(value.label, null, value.key == selected?.key, { select(value) })
                        }
                    }
                }
            }
        }
    }
}
