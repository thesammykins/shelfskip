package com.sammykins.player.feature.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.FilterChip
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.ToggleRow
import com.sammykins.player.core.designsystem.WideRow

@Composable
fun HomeSettings(
    preferences: HomePreferences,
    modifier: Modifier = Modifier,
    includeWatchlist: Boolean = true,
) {
    val layout = preferences.layout
    val ids = layout.ordered(preferences.names.keys).filter { includeWatchlist || it != WATCHLIST }
    var expanded by remember(preferences) { mutableStateOf<String?>(CONTINUE_WATCHING) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (includeWatchlist) {
            ToggleRow("Watchlist in menu", layout.menu, {
                preferences.update(layout.copy(menu = !layout.menu))
            })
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
                    if (shelf.visible) ShelfSample(shelf)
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
                    if (shelf.visible) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
        }
        if (layout != HomeLayout()) {
            var confirm by remember { mutableStateOf(false) }
            if (confirm) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip("Cancel", false, { confirm = false })
                    FilterChip("Reset Home", false, { preferences.update(HomeLayout()) })
                }
            } else {
                FilterChip("Reset Home", false, { confirm = true })
            }
        }
    }
}

private val samples =
    listOf(
        R.drawable.shelf_0,
        R.drawable.shelf_1,
        R.drawable.shelf_2,
        R.drawable.shelf_3,
        R.drawable.shelf_4,
        R.drawable.shelf_5,
    )

@Composable
private fun ShelfSample(shelf: Shelf) {
    BoxWithConstraints(Modifier.fillMaxWidth().clipToBounds()) {
        val height = minOf(68.dp, maxWidth / if (shelf.wide) 6 else 4)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            samples.take(shelf.limit ?: samples.size).forEachIndexed { i, resource ->
                val aspect =
                    when {
                        !shelf.wide -> 2f / 3f
                        shelf.id == CONTINUE_WATCHING && i == 0 -> 2f
                        shelf.id == CONTINUE_WATCHING -> 0.76f
                        else -> 16f / 9f
                    }
                Image(
                    painterResource(resource),
                    null,
                    Modifier.height(height).aspectRatio(aspect).clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop,
                )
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
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerText(name, style = PlayerTheme.type.bodyLarge)
            PlayerText(summary, style = PlayerTheme.type.label)
        }
    }
}
