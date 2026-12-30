package com.sammykins.player.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import com.sammykins.player.model.ServerStatus

class ServerFilter(
    val names: Map<String, String>,
    val selected: String?,
    val onSelect: (String?) -> Unit,
    /** Every server with nothing on show, whichever is selected. */
    val statuses: Map<String, ServerStatus>,
    val onRetry: () -> Unit,
    val hasResults: Boolean,
    val connecting: Boolean,
) {
    /** What to say above the page. A server that others can stand in for is only marked in the menu. */
    internal val problems: List<String> =
        when {
            selected != null -> listOf(selected)
            hasResults || connecting -> emptyList()
            else -> names.keys.toList()
        }.mapNotNull { id ->
            val name = names.getValue(id)
            when (statuses[id]) {
                ServerStatus.NotResponding -> "$name is offline"
                ServerStatus.NoAccess -> "Can’t access $name"
                ServerStatus.Connecting, null -> null
            }
        }
}

/**
 * A switch for each server in [names], by storage ID. The last one on stays on. The choices apply together, when the
 * viewer leaves, because turning off the server in use changes the page behind this.
 */
@Composable
fun ServerSwitches(
    names: Map<String, String>,
    off: Set<String>,
    onClose: (Set<String>) -> Unit,
) {
    var chosen by rememberSaveable(stateSaver = listSaver({ it.toList() }, { it.toSet() })) { mutableStateOf(off) }
    PlayerDialog({ onClose(chosen) }) { ServerSwitchPanel(names, chosen) { chosen = it } }
}

@Composable
internal fun ServerSwitchPanel(
    names: Map<String, String>,
    off: Set<String>,
    onChange: (Set<String>) -> Unit,
) {
    val first = remember { FocusRequester() }
    val remote = showsFocus()
    MenuPanel("Plex servers", Modifier.width(400.dp)) {
        RowGroup(
            names.entries.mapIndexed { index, (id, name) ->
                {
                    val on = id !in off
                    ToggleRow(
                        name,
                        on,
                        { onChange(if (on) off + id else off - id) },
                        if (index == 0) Modifier.focusRequester(first) else Modifier,
                        locked = on && names.keys.count { it !in off } == 1,
                    )
                }
            },
            Modifier.panelScroll(),
        )
    }
    LaunchedEffect(Unit) { if (remote) first.requestFocus() }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun ServerSwitchesPreview(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) = DialogPreview(profile = look.profile, panelTheme = look.theme) {
    ServerSwitchPanel(mapOf("a" to "Studio", "b" to "Loft", "c" to "Cabin"), setOf("b")) {}
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun LastServerPreview(
    @PreviewParameter(LookProvider::class) look: PreviewLook,
) = DialogPreview(profile = look.profile, panelTheme = look.theme) {
    ServerSwitchPanel(mapOf("a" to "Studio", "b" to "Loft"), setOf("b")) {}
}

@Preview(widthDp = 360, heightDp = 640)
@Preview(widthDp = 320, heightDp = 480, fontScale = 1.6f)
@Composable
private fun PhoneServerSwitchesPreview() =
    DialogPreview(input = Input.Touch) {
        ServerSwitchPanel(mapOf("a" to "Studio", "b" to "Loft", "c" to "Cabin"), setOf("b")) {}
    }

private val ServerStatus.label
    get() =
        when (this) {
            ServerStatus.Connecting -> "Connecting"
            ServerStatus.NotResponding -> "Not responding"
            ServerStatus.NoAccess -> "No access"
        }

/** The chip that names the server on show and opens the choices. */
@Composable
internal fun ServerMenu(filter: ServerFilter) {
    var expanded by remember { mutableStateOf(false) }
    val choices = listOf(null) + filter.names.keys

    fun name(id: String?) = if (id == null) "All servers" else filter.names.getValue(id)
    val anchor = remember { FocusRequester() }
    val current = remember { FocusRequester() }

    fun dismiss() {
        expanded = false
        anchor.requestFocus()
    }
    Box {
        FilterChip(
            name(filter.selected),
            false,
            { expanded = true },
            Modifier.focusRequester(anchor),
            cue = Cue.Open,
            opens = true,
        )
        DropdownMenu(expanded, ::dismiss, Modifier.widthIn(min = 220.dp, max = 360.dp)) {
            choices.forEach { id ->
                val selected = id == filter.selected
                val focus = if (selected) Modifier.focusRequester(current) else Modifier
                ChoiceRow(name(id), filter.statuses[id]?.label, selected, {
                    dismiss()
                    filter.onSelect(id)
                }, Modifier.padding(horizontal = 8.dp).then(focus))
            }
            LaunchedEffect(Unit) { current.requestFocus() }
        }
    }
    LaunchedEffect(filter.hasResults) { if (!filter.hasResults) anchor.requestFocus() }
}

@Composable
internal fun ServerPicker(
    filter: ServerFilter,
    menu: Boolean = true,
) {
    if (!menu && filter.problems.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        if (menu) ServerMenu(filter)
        if (filter.problems.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val message = filter.problems.joinToString(" · ")
                PlayerText(message, Modifier.weight(1f), PlayerTheme.type.label, maxLines = 2)
                RatingButton(ButtonAction("Try again", filter.onRetry, PlayerIcons.Refresh))
            }
        }
    }
}
