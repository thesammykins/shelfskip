package com.sammykins.player.core.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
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
