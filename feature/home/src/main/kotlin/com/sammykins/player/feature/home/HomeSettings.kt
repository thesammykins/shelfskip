package com.sammykins.player.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.FilterChip
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.WideRow

@Composable
fun HomeSettings(
    preferences: HomePreferences,
    modifier: Modifier = Modifier,
) {
    val layout = preferences.layout
    val ids = layout.ordered(preferences.names.keys)
    var expanded by remember(preferences) { mutableStateOf<String?>(CONTINUE_WATCHING) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ShelfRow("Watchlist in menu", if (layout.menu) "On" else "Off") {
            preferences.update(layout.copy(menu = !layout.menu))
        }
        ids.forEachIndexed { index, id ->
            key(id) {
                val shelf = layout.shelf(id)
                val format = if (shelf.wide) "Wide" else "Posters"
                val summary = if (shelf.visible) "$format · ${shelf.limit ?: "All"}" else "Hidden"
                ShelfRow(preferences.names.getValue(id), summary) { expanded = if (expanded == id) null else id }
                if (expanded == id) {
                    fun change(next: Shelf) = preferences.update(layout.copy(shelves = layout.shelves + (id to next)))

                    fun move(to: Int) {
                        val order = ids.toMutableList().apply { add(to, removeAt(index)) }
                        preferences.update(layout.copy(order = order))
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            if (shelf.visible) "Shown" else "Hidden",
                            shelf.visible,
                            { change(shelf.copy(visible = !shelf.visible)) },
                        )
                        if (index > 0) FilterChip("Move up", false, { move(index - 1) })
                        if (index < ids.lastIndex) FilterChip("Move down", false, { move(index + 1) })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip("Wide", shelf.wide, { change(shelf.copy(wide = true)) })
                        FilterChip("Posters", !shelf.wide, { change(shelf.copy(wide = false)) })
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        limits.forEach { count ->
                            FilterChip(count?.toString() ?: "All", count == shelf.limit, {
                                change(shelf.copy(limit = count))
                            }, horizontalPadding = 12.dp)
                        }
                    }
                }
            }
        }
        if (layout != HomeLayout()) {
            var confirm by remember { mutableStateOf(false) }
            if (confirm) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip("Cancel", false, { confirm = false })
                    FilterChip("Reset Home", false, { preferences.update(HomeLayout()) })
                }
            } else {
                FilterChip("Restore defaults", false, { confirm = true })
            }
        }
    }
}

@Composable
private fun ShelfRow(
    name: String,
    summary: String,
    onClick: () -> Unit,
) {
    WideRow(onClick) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerText(name, Modifier.weight(1f), style = PlayerTheme.type.bodyLarge)
            PlayerText(summary, style = PlayerTheme.type.label)
        }
    }
}
