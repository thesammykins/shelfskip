package com.sammykins.player.feature.library

import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.window.Dialog
import androidx.core.content.edit
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ButtonGroup
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.FilterChip
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.Panel
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.plex.LibraryChoice
import com.sammykins.player.plex.LibraryFilter
import com.sammykins.player.plex.LibraryQuery
import com.sammykins.player.plex.LibrarySort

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

private val LibrarySort.label: String
    get() =
        when (this) {
            LibrarySort.Title -> "Title"
            LibrarySort.Added -> "Date added"
            LibrarySort.Released -> "Release date"
            LibrarySort.Rating -> "Rating"
            LibrarySort.LastWatched -> "Last watched"
        }

internal val LibraryQuery.filterCount: Int get() = filters.size + listOf(hdr, unwatched).count { it }

@Composable
internal fun LibraryControls(
    query: LibraryQuery,
    choices: suspend (LibraryFilter) -> List<LibraryChoice>,
    onApply: (LibraryQuery) -> Unit,
) {
    var sorting by remember { mutableStateOf(false) }
    var filtering by remember { mutableStateOf(false) }
    val order = if (query.descending) "↓" else "↑"
    val count = query.filterCount
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip("${query.sort.label} $order", false, { sorting = true }, horizontalPadding = 10.dp)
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
            horizontalPadding = 10.dp,
        )
        if (sorting) {
            Dialog({ sorting = false }) {
                Panel(Modifier.widthIn(max = 360.dp)) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        PlayerText("Sort by", style = PlayerTheme.type.title)
                        val focus = remember { FocusRequester() }
                        for (sort in LibrarySort.entries) {
                            val current = sort == query.sort
                            FilterChip(
                                if (current) "${sort.label} $order" else sort.label,
                                current,
                                {
                                    sorting = false
                                    val descending = if (current) !query.descending else sort != LibrarySort.Title
                                    onApply(query.copy(sort = sort, descending = descending))
                                },
                                if (current) Modifier.focusRequester(focus) else Modifier,
                            )
                        }
                        LaunchedEffect(Unit) { focus.requestFocus() }
                    }
                }
            }
        }
        if (filtering) {
            var draft by remember { mutableStateOf(query) }
            var picker by remember { mutableStateOf<LibraryFilter?>(null) }

            fun back() {
                if (picker == null) filtering = false else picker = null
            }
            Dialog(::back) {
                Panel(Modifier.widthIn(max = 380.dp)) {
                    val filter = picker
                    if (filter == null) {
                        FilterOptions(draft, { draft = it }, { picker = it }) {
                            filtering = false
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
}

@Composable
internal fun FilterOptions(
    draft: LibraryQuery,
    update: (LibraryQuery) -> Unit,
    choose: (LibraryFilter) -> Unit,
    apply: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PlayerText("Filters", style = PlayerTheme.type.title)
        LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
            for (filter in LibraryFilter.entries) {
                item {
                    WideRow({ choose(filter) }, Modifier.fillMaxWidth()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            PlayerText(filter.name)
                            PlayerText(draft.filters[filter]?.label ?: "Any", Modifier.weight(1f), maxLines = 1)
                            PlayerText("›")
                        }
                    }
                }
            }
        }
        ButtonGroup(
            listOf(
                ButtonAction("Clear", {
                    update(LibraryQuery(draft.sort, draft.descending))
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
    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PlayerText(filter.name, style = PlayerTheme.type.title)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            FilterChip("Any", selected == null, { select(null) }, Modifier.focusRequester(focus))
            FilterChip("Back", false, back)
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
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(values) { value ->
                            FilterChip(value.label, value.key == selected?.key, { select(value) })
                        }
                    }
                }
            }
        }
    }
}
