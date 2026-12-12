package com.sammykins.quest.spatial

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.ToolbarButton

@Composable
fun NowPlaying(
    title: String,
    playing: Boolean,
    onToggle: () -> Unit,
    onShowVideo: () -> Unit,
    onClose: () -> Unit,
) {
    var confirming by remember(title) { mutableStateOf(false) }
    BackHandler(enabled = confirming) { confirming = false }
    PlaybackBar(title, playing, confirming, onToggle, onShowVideo, { confirming = !confirming }, onClose)
}

@Composable
private fun PlaybackBar(
    title: String,
    playing: Boolean,
    confirming: Boolean,
    onToggle: () -> Unit,
    onShowVideo: () -> Unit,
    onChangeConfirmation: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = PlayerTheme.colors
    val label = if (confirming) "Close video?" else title
    BoxWithConstraints(Modifier.fillMaxWidth().background(colors.surfaceContainer)) {
        val narrow = maxWidth < 460.dp
        val gap = if (narrow) 8.dp else 12.dp
        Column(
            Modifier.padding(horizontal = if (narrow) 12.dp else 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            if (narrow) {
                PlayerText(label, style = PlayerTheme.type.title, color = colors.onSurface, maxLines = 1)
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!narrow) {
                    PlayerText(label, Modifier.weight(1f), PlayerTheme.type.title, colors.onSurface, maxLines = 1)
                }
                val button = if (narrow) Modifier.weight(1f).height(56.dp) else Modifier.height(56.dp)
                if (confirming) {
                    val cancel = remember { FocusRequester() }
                    LaunchedEffect(cancel) { cancel.requestFocus() }
                    PlayerButton(ButtonAction("Cancel", onChangeConfirmation), button.focusRequester(cancel))
                    PlayerButton(ButtonAction("Close video", onClose, primary = true), button)
                } else {
                    val icon = if (playing) PlayerIcons.Pause else PlayerIcons.Play
                    PlayerButton(
                        ButtonAction(icon.name, onToggle, icon, primary = true, iconOnly = true),
                        Modifier.size(56.dp),
                    )
                    PlayerButton(ButtonAction("Show video", onShowVideo), button)
                    ToolbarButton(PlayerIcons.ClosePlayer, null, onChangeConfirmation, Modifier.size(56.dp))
                }
            }
        }
    }
}

@Preview(widthDp = 640)
@Composable
private fun PlayingPreview() {
    PlayerTheme(input = Input.Touch) { NowPlaying("Last Train North", true, {}, {}, {}) }
}

@Preview(widthDp = 320)
@Composable
private fun PausedPreview() {
    PlayerTheme(input = Input.Touch) {
        NowPlaying("Last Train North: The Long Way Through the Mountains", false, {}, {}, {})
    }
}

@Preview(widthDp = 320)
@Composable
private fun ConfirmClosePreview() {
    PlayerTheme(input = Input.Touch) { PlaybackBar("Last Train North", true, true, {}, {}, {}, {}) }
}
