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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp

class ServerFilter(
    val names: Map<String, String>,
    val selected: String?,
    val onSelect: (String?) -> Unit,
    val failures: List<String>,
    val onRetry: () -> Unit,
    val hasResults: Boolean,
    val connecting: Boolean,
)

@Composable
internal fun ServerPicker(filter: ServerFilter) {
    var expanded by remember { mutableStateOf(false) }
    val choices = listOf(null) + filter.names.keys

    fun name(id: String?) = if (id == null) "All servers" else filter.names.getValue(id)
    val anchor = remember { FocusRequester() }
    val current = remember { FocusRequester() }

    fun dismiss() {
        expanded = false
        anchor.requestFocus()
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Box {
                WideRow({ expanded = true }, Modifier.focusRequester(anchor), cue = Cue.Open) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        PlayerText(
                            name(filter.selected),
                            Modifier.weight(1f, fill = false),
                            PlayerTheme.type.label,
                            maxLines = 1,
                        )
                        Icon(PlayerIcons.Chevron, null, Modifier.size(18.dp).rotate(90f))
                    }
                }
                DropdownMenu(expanded, ::dismiss, Modifier.widthIn(min = 220.dp, max = 360.dp)) {
                    choices.forEach { id ->
                        val selected = id == filter.selected
                        val focus = if (selected) Modifier.focusRequester(current) else Modifier
                        ChoiceRow(name(id), null, selected, {
                            dismiss()
                            filter.onSelect(id)
                        }, Modifier.padding(horizontal = 8.dp).then(focus))
                    }
                    LaunchedEffect(Unit) { current.requestFocus() }
                }
            }
        }
        if (filter.failures.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val message = filter.failures.joinToString(" · ")
                PlayerText(message, Modifier.weight(1f), PlayerTheme.type.label, maxLines = 2)
                RatingButton(ButtonAction("Try again", filter.onRetry, PlayerIcons.Refresh))
            }
        }
    }
    LaunchedEffect(filter.hasResults) { if (!filter.hasResults) anchor.requestFocus() }
}
