package com.sammykins.player.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
fun CastPlayer(
    device: String,
    title: String,
    durationMs: Long,
    positionMs: Long,
    playing: Boolean,
    toggle: () -> Unit,
    seek: (Long) -> Unit,
    playHere: () -> Unit,
    menu: () -> Unit,
    quality: String,
    changeQuality: () -> Unit,
    modifier: Modifier = Modifier,
    /** Seconds each button moves the film. */
    skipBack: Int = 10,
    skipForward: Int = 10,
) {
    val colors = PlayerTheme.colors
    val hinge = rememberHinge()
    val below = with(LocalDensity.current) { hinge?.bottom?.toDp() ?: 80.dp }
    var preview by remember { mutableStateOf<Long?>(null) }
    val shown = preview ?: positionMs
    val background = Brush.verticalGradient(listOf(colors.primaryContainer.copy(alpha = 0.55f), colors.surface))
    Box(modifier.fillMaxSize().background(colors.surface).background(background)) {
        Row(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerText(device, Modifier.weight(1f), color = colors.onSurface, maxLines = 1, marquee = true)
            FilledTonalButton(onClick = playHere) { PlayerText("Play here", style = PlayerTheme.type.label) }
            FilledIconButton(onClick = menu, modifier = Modifier.size(48.dp)) {
                Icon(PlayerIcons.Cast, contentDescription = "Cast controls")
            }
        }
        val sides = WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
        val insets = if (hinge == null) WindowInsets.safeDrawing else WindowInsets.safeDrawing.only(sides)
        Column(
            Modifier
                .align(Alignment.Center)
                .widthIn(max = 840.dp)
                .fillMaxSize()
                .windowInsetsPadding(insets)
                .padding(top = below)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.SpaceEvenly,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalIconButton(
                    onClick = { seek((positionMs - skipBack * 1_000L).coerceAtLeast(0)) },
                    modifier = Modifier.size(52.dp).semantics { contentDescription = "Back $skipBack seconds" },
                ) { PlayerText("−$skipBack") }
                PlayToggle(playing, toggle)
                FilledTonalIconButton(
                    onClick = { seek((positionMs + skipForward * 1_000L).coerceAtMost(durationMs)) },
                    modifier = Modifier.size(52.dp).semantics { contentDescription = "Forward $skipForward seconds" },
                ) { PlayerText("+$skipForward") }
            }
            Column(Modifier.fillMaxWidth().padding(top = 16.dp)) {
                PlayerText(
                    title,
                    style = PlayerTheme.type.title,
                    color = colors.onSurface,
                    maxLines = 1,
                    marquee = true,
                )
                Timeline(
                    shown = shown.toFloat() / durationMs,
                    playback = positionMs.toFloat() / durationMs,
                    playing = playing,
                    marks = emptyList(),
                    onClick = toggle,
                    onPick = { fraction, done ->
                        val position = (durationMs * fraction.toDouble()).toLong()
                        preview = if (done) null else position
                        if (done) seek(position)
                    },
                    onCancelPick = { preview = null },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    PlayerText(time(shown), style = PlayerTheme.type.label, color = colors.onSurface)
                    PlayerText(time(durationMs), style = PlayerTheme.type.label, color = colors.onSurfaceVariant)
                }
                FilledTonalButton(onClick = changeQuality, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    PlayerText("Quality · $quality", style = PlayerTheme.type.label)
                }
            }
        }
    }
}
