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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.ToolbarButton
import com.sammykins.player.core.designsystem.time
import com.sammykins.player.feature.player.PlaybackRemote
import kotlinx.coroutines.delay

@Composable
fun NowPlaying(
    control: PlaybackRemote.Controls,
    browsing: Boolean,
    onShowVideo: () -> Unit,
    onCinema: () -> Unit,
) {
    var confirming by remember(control.title) { mutableStateOf(false) }
    var left by remember(control) { mutableLongStateOf(control.remainingMs()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(control, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                left = control.remainingMs()
                delay(1_000)
            }
        }
    }
    BackHandler(enabled = confirming) { confirming = false }
    PlaybackBar(
        control.title,
        control.playing,
        confirming,
        control.thumbnail,
        left,
        control.toggle,
        onShowVideo,
        { confirming = !confirming },
        control.close,
        onCinema,
        browsing,
    )
}

@Composable
private fun PlaybackBar(
    title: String,
    playing: Boolean,
    confirming: Boolean,
    thumbnail: String?,
    remainingMs: Long,
    onToggle: () -> Unit,
    onShowVideo: () -> Unit,
    onChangeConfirmation: () -> Unit,
    onClose: () -> Unit,
    onCinema: () -> Unit = {},
    browsing: Boolean = false,
) {
    val colors = PlayerTheme.colors
    val label = if (confirming) "Close video?" else title
    BoxWithConstraints(Modifier.fillMaxWidth().background(colors.surfaceContainer)) {
        val narrow = maxWidth < 660.dp * LocalDensity.current.fontScale
        val gap = if (narrow) 8.dp else 12.dp
        val details = @Composable { modifier: Modifier ->
            Row(
                modifier,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                if (!confirming && thumbnail != null) {
                    AsyncImage(
                        thumbnail,
                        null,
                        Modifier.size(100.dp, 56.dp).clip(RoundedCornerShape(12.dp)),
                        contentScale = ContentScale.Crop,
                    )
                }
                Column {
                    PlayerText(label, style = PlayerTheme.type.title, color = colors.onSurface, maxLines = 1)
                    if (!confirming && remainingMs > 0) {
                        PlayerText(
                            "${time(remainingMs + 999)} left",
                            style = PlayerTheme.type.readout,
                            color = colors.primary,
                        )
                    }
                }
            }
        }
        Column(
            Modifier.padding(horizontal = if (narrow) 12.dp else 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            if (narrow) details(Modifier.fillMaxWidth())
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!narrow) details(Modifier.weight(1f))
                val button = if (narrow) Modifier.weight(1f).height(60.dp) else Modifier.height(60.dp)
                if (confirming) {
                    val cancel = remember { FocusRequester() }
                    LaunchedEffect(cancel) { cancel.requestFocus() }
                    PlayerButton(ButtonAction("Cancel", onChangeConfirmation), button.focusRequester(cancel))
                    PlayerButton(ButtonAction("Close video", onClose, primary = true), button)
                } else {
                    val icon = if (playing) PlayerIcons.Pause else PlayerIcons.Play
                    PlayerButton(
                        ButtonAction(icon.name, onToggle, icon, primary = true, iconOnly = true),
                        Modifier.size(60.dp),
                    )
                    PlayerButton(ButtonAction(if (browsing) "Video" else "Browse", onShowVideo), button)
                    PlayerButton(ButtonAction("Cinema", onCinema), button)
                    ToolbarButton(PlayerIcons.ClosePlayer, null, onChangeConfirmation, Modifier.size(60.dp))
                }
            }
        }
    }
}

@Preview(widthDp = 640)
@Composable
private fun PlayingPreview() {
    PlayerTheme(input = Input.Touch) { PlaybackBar("Last Train North", true, false, null, 2420000, {}, {}, {}, {}) }
}

@Preview(widthDp = 320)
@Composable
private fun PausedPreview() {
    PlayerTheme(input = Input.Touch) {
        PlaybackBar("Last Train North: The Long Way Through the Mountains", false, false, null, 345000, {}, {}, {}, {})
    }
}

@Preview(widthDp = 320)
@Composable
private fun ConfirmClosePreview() {
    PlayerTheme(input = Input.Touch) { PlaybackBar("Last Train North", true, true, null, 345000, {}, {}, {}, {}) }
}
