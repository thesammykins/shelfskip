package com.sammykins.player.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.sammykins.player.core.designsystem.ChoiceMenu
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PreferenceRow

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
