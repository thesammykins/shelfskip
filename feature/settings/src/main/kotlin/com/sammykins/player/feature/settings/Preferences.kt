package com.sammykins.player.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.sammykins.player.core.designsystem.ChoiceMenu
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PreferenceRow
import com.sammykins.player.playback.BufferSize

@Composable
internal fun <T> Picker(
    title: String,
    selected: T,
    options: () -> List<T>,
    name: (T) -> String,
    choose: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    PreferenceRow(title, name(selected), { open = true })
    if (open) {
        PlayerDialog(onDismissRequest = { open = false }) {
            ChoiceMenu(title, remember { options() }, selected, name) {
                open = false
                choose(it)
            }
        }
    }
}

/** The row shows the size alone. Each choice says what it holds. */
@Composable
internal fun BufferPicker(
    selected: BufferSize,
    choose: (BufferSize) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    PreferenceRow("Buffer", selected.short, { open = true })
    if (open) {
        PlayerDialog(onDismissRequest = { open = false }) {
            ChoiceMenu("Buffer", remember { BufferSize.offered() }, selected, { it.label }) {
                open = false
                choose(it)
            }
        }
    }
}
