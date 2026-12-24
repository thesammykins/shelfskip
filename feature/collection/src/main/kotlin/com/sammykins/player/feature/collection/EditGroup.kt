package com.sammykins.player.feature.collection

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.ArrangeList
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.DeleteButton
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.DialogPreview
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.Panel
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.ToolbarButton
import com.sammykins.player.core.designsystem.focusRoom
import com.sammykins.player.core.designsystem.panelScroll
import com.sammykins.player.core.designsystem.requestAnnouncedFocus
import com.sammykins.player.core.designsystem.showsFocus
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.GroupEdit
import com.sammykins.player.model.GroupEntry
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind

/** How many rows the editor lists before **Show more**. */
private const val ROWS = 100

/** Changes go to the server as they are made, so there is nothing to save. */
@Composable
internal fun EditGroup(
    group: Title,
    state: EditState,
    onRetry: () -> Unit,
    onArrange: (List<String>) -> Unit,
    onRemove: (String) -> Unit,
    onDelete: () -> Unit,
    onClose: () -> Unit,
) {
    var deleting by remember { mutableStateOf(false) }
    PlayerDialog({ if (deleting) deleting = false else onClose() }) {
        if (deleting) {
            DeleteGroup(group, onDelete) { deleting = false }
        } else {
            EditPanel(group, state, onRetry, onArrange, onRemove, { deleting = true }, onClose)
        }
    }
}

@Composable
private fun DeleteGroup(
    group: Title,
    delete: () -> Unit,
    cancel: () -> Unit,
) {
    val playlist = group.kind is TitleKind.Playlist
    DialogPanel("Delete ${group.name}?") {
        PlayerText("Its titles stay in your library.")
        val focus = remember { FocusRequester() }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            PlayerButton(ButtonAction("Cancel", cancel, cue = Cue.Back), Modifier.focusRequester(focus))
            DeleteButton(group.name, if (playlist) "Delete playlist" else "Delete collection", delete)
        }
        val remote = showsFocus()
        LaunchedEffect(Unit) { if (remote) focus.requestFocus() }
    }
}

@Composable
private fun EditPanel(
    group: Title,
    state: EditState,
    retry: () -> Unit,
    arrange: (List<String>) -> Unit,
    remove: (String) -> Unit,
    delete: () -> Unit,
    close: () -> Unit,
) {
    val back = remember { FocusRequester() }
    val scroll = rememberScrollState()
    Panel {
        Column(Modifier.padding(if (touch()) 8.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val action = ButtonAction("Back", close, PlayerIcons.Back, iconOnly = true, cue = Cue.Back)
                PlayerButton(action, Modifier.focusRequester(back))
                PlayerText(group.name, Modifier.weight(1f), style = PlayerTheme.type.headline, maxLines = 1)
                if ((state as? EditState.Ready)?.edit?.deletable == true) DeleteButton(group.name, null, delete)
            }
            Column(
                // Room for the glow around a focused row.
                Modifier.panelScroll(scroll).padding(focusRoom / 2),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (state) {
                    EditState.Loading -> {
                        Loading()
                    }

                    EditState.Failed -> {
                        CatalogMessage("Can’t load these titles.", retry = retry)
                    }

                    is EditState.Ready -> {
                        if (state.refused) PlayerText("Couldn’t save that change.")
                        Entries(state.edit, scroll, back, arrange, remove)
                    }
                }
            }
        }
    }
    val remote = showsFocus()
    LaunchedEffect(Unit) { if (remote) back.requestAnnouncedFocus() }
}

@Composable
private fun Entries(
    edit: GroupEdit,
    scroll: ScrollState,
    back: FocusRequester,
    arrange: (List<String>) -> Unit,
    remove: (String) -> Unit,
) {
    var limit by remember { mutableStateOf(ROWS) }
    val ids = edit.entries.map { it.id }
    val titles = edit.entries.associate { it.id to it.title }
    val shown = ids.take(limit)
    // Once a row goes, the remote moves to the next one's button.
    var next by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val remote = showsFocus()
    val action: @Composable (String) -> Unit = { id ->
        ToolbarButton(
            PlayerIcons.ClosePlayer,
            null,
            {
                val at = ids.indexOf(id)
                next = ids.getOrNull(at + 1) ?: ids.getOrNull(at - 1) ?: ""
                remove(id)
            },
            if (id == next) Modifier.focusRequester(focus) else Modifier,
            contentDescription = "Remove ${titles.getValue(id).name}",
            cue = Cue.Tap,
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (ids.isEmpty()) CatalogMessage("Nothing here now.")
        if (edit.ordered) {
            var open by remember { mutableStateOf<String?>(null) }
            ArrangeList(
                ids = shown,
                name = { titles.getValue(it).name },
                open = open,
                onOpen = { id -> open = id.takeIf { open != id } },
                onClose = { open = null },
                onArrange = { arrange(it + ids.drop(limit)) },
                scroll = scroll,
                focus = remember { FocusRequester() },
                label = { EntryLabel(titles.getValue(it)) },
                action = action,
            ) { id ->
                val others = ids - id
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlayerButton(ButtonAction("Move to top", { arrange(listOf(id) + others) }))
                    PlayerButton(ButtonAction("Move to end", { arrange(others + id) }))
                }
            }
        } else {
            for (id in shown) {
                Row(
                    Modifier.padding(start = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) { EntryLabel(titles.getValue(id)) }
                    action(id)
                }
            }
        }
        if (ids.size > limit) PlayerButton(ButtonAction("Show more", { limit += ROWS }))
    }
    LaunchedEffect(ids) {
        if (remote && next != null) {
            if (next in ids) {
                focus.requestFocus()
            } else {
                back.requestFocus()
            }
        }
    }
}

@Composable
private fun EntryLabel(title: Title) {
    Column {
        PlayerText(title.name, style = PlayerTheme.type.title, maxLines = 1)
        title.subtitle()?.let { PlayerText(it, style = PlayerTheme.type.label, maxLines = 1) }
    }
}

private val example =
    GroupEdit(
        listOf("The Last Transit", "After the Signal", "Night Current").mapIndexed { index, name ->
            GroupEntry("$index", Title("$index", name, 0, 0, TitleKind.Movie(2018 + index)))
        },
        ordered = true,
        deletable = true,
    )

private val group = Title("p", "Rainy Sunday", 0, 0, TitleKind.Playlist(3))

@Composable
private fun Example(state: EditState) = DialogPreview { EditPanel(group, state, {}, {}, {}, {}, {}) }

@Preview(widthDp = 640, heightDp = 420)
@Composable
private fun EditPlaylist() = Example(EditState.Ready(example))

@Preview(widthDp = 640, heightDp = 420)
@Composable
private fun EditCollectionRefused() = Example(EditState.Ready(example.copy(ordered = false), refused = true))

@Preview(widthDp = 640, heightDp = 300)
@Composable
private fun EditFailed() = Example(EditState.Failed)

@Preview(widthDp = 640, heightDp = 300)
@Composable
private fun EditLoading() = Example(EditState.Loading)

@Preview(widthDp = 480, heightDp = 260)
@Composable
private fun DeletePlaylist() = DialogPreview { DeleteGroup(group, {}, {}) }
