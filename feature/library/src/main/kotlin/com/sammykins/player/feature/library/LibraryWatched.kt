package com.sammykins.player.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.MenuPanel
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.WatchedDialog
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Marks a title watched. A show can be marked whole or by season. */
@Suppress("ktlint:compose:modifier-missing-check")
@Composable
fun LibraryWatched(
    loadSeasons: (Title) -> List<Title>,
    title: Title,
    onChange: suspend (Title, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var choosing by remember { mutableStateOf(false) }
    var season by remember { mutableStateOf<Title?>(null) }
    val target = season ?: title
    val show = title.kind is TitleKind.Show
    if (!choosing) {
        WatchedDialog(
            if (season == null) title.name else "${title.name} · ${target.name}",
            target.watched,
            show,
            onDismiss,
            { onChange(target, it) },
            if (show && season == null) ({ choosing = true }) else null,
        )
    } else {
        PlayerDialog({ choosing = false }) {
            MenuPanel(title.name) {
                var attempt by remember { mutableIntStateOf(0) }
                val load by rememberUpdatedState(loadSeasons)
                val result by produceState<Result<List<Title>>?>(null, attempt) {
                    value = null
                    value = withContext(Dispatchers.IO) { runCatching { load(title) } }
                }
                val seasons = result?.getOrNull()
                val focus = remember { FocusRequester() }
                when {
                    result == null -> {
                        Loading()
                    }

                    seasons == null -> {
                        CatalogMessage("Can’t load seasons.", retry = { attempt++ })
                    }

                    seasons.isEmpty() -> {
                        PlayerText("No seasons available.")
                    }

                    else -> {
                        val list = rememberLazyListState()
                        LazyColumn(
                            Modifier.weight(1f, fill = false).frostedEdges(list, vertical = true),
                            state = list,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(seasons) { item ->
                                WideRow({
                                    season = item
                                    choosing = false
                                }, Modifier.fillMaxWidth()) { PlayerText(item.name) }
                            }
                        }
                    }
                }
                PlayerButton(ButtonAction("Back", { choosing = false }, cue = Cue.Back), Modifier.focusRequester(focus))
                LaunchedEffect(Unit) { focus.requestFocus() }
            }
        }
    }
}
