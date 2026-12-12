package com.sammykins.player.core.designsystem

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ListItem
import androidx.tv.material3.ListItemDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Tab
import androidx.tv.material3.TabRow
import androidx.tv.material3.LocalContentColor as TvLocalContentColor

/*
 * The player's controls: a timeline drawn with Material's wavy progress indicator, Material's
 * floating toolbar, and tv-material list rows and tabs for the track sheet and the chapter shelf.
 */

private val TimelineHeight = 20.dp
private val PreviewGap = 12.dp

/**
 * The timeline. The played part is Material's wavy line, which waves while [playing] and lies flat
 * when paused; the rest is the flat track, broken at each chapter in [marks]. Under D-pad focus the
 * line thickens and a playhead appears at [shown], the playback position or the spot being
 * previewed. While previewing, a mark stays at [playback] and [preview] rises from the playhead.
 * Every position is a fraction of the film, from 0 to 1.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Timeline(
    shown: Float,
    playback: Float,
    playing: Boolean,
    marks: List<Float>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    preview: (@Composable () -> Unit)? = null,
    onPick: ((fraction: Float, done: Boolean) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    // On a touch screen a tap jumps to its spot and a drag scrubs along, reported through [onPick].
    val pick by rememberUpdatedState(onPick)
    val at = shown.coerceIn(0f, 1f)
    val touchPick =
        if (touch() && onPick != null) {
            Modifier
                .clearAndSetSemantics {
                    contentDescription = "Playback position"
                    progressBarRangeInfo = ProgressBarRangeInfo(at, 0f..1f)
                    setProgress { fraction ->
                        pick?.invoke(fraction.coerceIn(0f, 1f), true)
                        true
                    }
                }.pointerInput(Unit) {
                    detectTapGestures { pick?.invoke((it.x / size.width).coerceIn(0f, 1f), true) }
                }.pointerInput(Unit) {
                    var at = 0f
                    detectHorizontalDragGestures(
                        onDragStart = {
                            at = (it.x / size.width).coerceIn(0f, 1f)
                            pick?.invoke(at, false)
                        },
                        onDragEnd = { pick?.invoke(at, true) },
                        onDragCancel = { pick?.invoke(at, true) },
                    ) { change, _ ->
                        change.consume()
                        at = (change.position.x / size.width).coerceIn(0f, 1f)
                        pick?.invoke(at, false)
                    }
                }
        } else {
            Modifier
        }
    val focused by interaction.collectIsFocusedAsState()
    val width by animateDpAsState(if (focused) 6.dp else 4.dp, PlayerTheme.fastSpatial(), label = "stroke")
    val knob by animateFloatAsState(if (focused) 1f else 0f, PlayerTheme.fastSpatial(), label = "knob")
    Layout(
        content = {
            ClickSurface(
                onClick = onClick,
                modifier = Modifier.fillMaxWidth().height(if (touch()) 48.dp else TimelineHeight).then(touchPick),
                takesTouch = onPick == null,
                shape = ClickableSurfaceDefaults.shape(shape = Pill),
                colors =
                    ClickableSurfaceDefaults.colors(
                        containerColor = Color.Transparent,
                        focusedContainerColor = Color.Transparent,
                        pressedContainerColor = Color.Transparent,
                    ),
                scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
                interactionSource = interaction,
            ) {
                val px = with(LocalDensity.current) { width.toPx() }
                val stroke = Stroke(px, cap = StrokeCap.Round)
                LinearWavyProgressIndicator(
                    progress = { at },
                    modifier = Modifier.fillMaxWidth().height(TimelineHeight).align(Alignment.Center),
                    color = colors.primary,
                    trackColor = colors.onSurface.copy(alpha = 0.55f),
                    stroke = stroke,
                    trackStroke = stroke,
                    // The track's end needs no dot: the playhead marks the position.
                    stopSize = 0.dp,
                    amplitude = { if (playing) 1f else 0f },
                )
                Canvas(Modifier.matchParentSize()) {
                    val y = size.height / 2
                    val gap = 3.dp.toPx()
                    for (mark in marks) {
                        if (mark > at + 0.004f && mark < 1f) {
                            drawRect(Color.Black, Offset(mark * size.width - gap / 2, y - px), Size(gap, px * 2))
                        }
                    }
                    if (preview != null) {
                        val x = playback.coerceIn(0f, 1f) * size.width
                        drawRect(
                            colors.onSurface.copy(alpha = 0.7f),
                            Offset(x - 1.dp.toPx(), 0f),
                            Size(2.dp.toPx(), size.height),
                        )
                    }
                    if (knob > 0f) {
                        val center = Offset(at * size.width, y)
                        drawCircle(colors.primary.copy(alpha = 0.35f * knob), 14.dp.toPx() * knob, center)
                        drawCircle(colors.inverseSurface, 8.dp.toPx() * knob, center)
                    }
                }
            }
            if (preview != null) Box { preview() }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val bar = measurables[0].measure(constraints)
        val above = measurables.getOrNull(1)?.measure(constraints.copy(minWidth = 0, minHeight = 0))
        layout(bar.width, bar.height) {
            bar.place(0, 0)
            if (above != null) {
                val x =
                    (at * bar.width - above.width / 2f).toInt().coerceIn(
                        0,
                        (bar.width - above.width).coerceAtLeast(0),
                    )
                above.place(x, -above.height - PreviewGap.roundToPx())
            }
        }
    }
}

/**
 * A frame from the film over the timeline while scrubbing, with [caption] under it, such as the chapter.
 * Without an [image], because the server has no preview frames, only the caption shows.
 */
@Composable
fun ScrubPreview(
    caption: String?,
    modifier: Modifier = Modifier,
    image: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.large
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        if (image != null) {
            Box(
                Modifier
                    .width(224.dp)
                    .aspectRatio(16f / 9f)
                    .clip(shape)
                    .background(Color.Black)
                    .border(2.dp, colors.inverseSurface, shape),
                contentAlignment = Alignment.Center,
            ) { image() }
        }
        if (caption != null) {
            Spacer(Modifier.height(6.dp))
            PlayerText(caption, style = PlayerTheme.type.caption, color = colors.onSurface, maxLines = 1)
        }
    }
}

/**
 * Material's floating toolbar for the player's buttons. In the Glass theme it is tinted, never
 * blurred, because it sits over video.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PlayerToolbar(
    modifier: Modifier = Modifier,
    onRemoteClose: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val glass = LocalGlass.current
    val container = if (glass) glassTint(colors.surfaceContainerHigh) else colors.surfaceContainerHigh
    HorizontalFloatingToolbar(
        expanded = true,
        modifier =
            if (glass) {
                modifier.litEdge(colors.onSurface.copy(alpha = LocalDisplayProfile.current.edgeAlpha), Pill)
            } else {
                modifier
            },
        colors =
            FloatingToolbarDefaults.standardFloatingToolbarColors(
                toolbarContainerColor = container,
                toolbarContentColor = colors.onSurface,
            ),
        content = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                content()
                if (onRemoteClose != null && !touch()) ToolbarButton(PlayerIcons.ClosePlayer, null, onRemoteClose)
            }
        },
    )
}

/** A toolbar button: an icon, with the [label] beside it when given, such as the track in use. */
@Composable
fun ToolbarButton(
    icon: ImageVector,
    label: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    ClickSurface(
        onClick = onClick,
        modifier = if (label == null) modifier.size(48.dp) else modifier.height(48.dp),
        shape = ClickableSurfaceDefaults.shape(shape = Pill),
        colors =
            clickColors(
                containerColor = Color.Transparent,
                contentColor = colors.onSurface,
                focusedContainerColor = colors.inverseSurface,
                focusedContentColor = colors.inverseOnSurface,
            ),
        scale = clickScale(focusedScale = FocusScale.BUTTON),
        glow = clickGlow(focusedGlow = focusGlow()),
    ) {
        Bridged {
            Row(
                Modifier.align(Alignment.Center).padding(horizontal = if (label == null) 0.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(icon, contentDescription = if (label == null) icon.name else null, Modifier.size(22.dp))
                if (label != null) PlayerText(label, style = PlayerTheme.type.label, maxLines = 1)
            }
        }
    }
}

/** Put the codec below the language on touch so commentary tracks keep their distinguishing text. */
@Composable
fun ChoiceRow(
    label: String,
    detail: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val bridged: @Composable (@Composable () -> Unit) -> Unit = { inner ->
        CompositionLocalProvider(LocalContentColor provides TvLocalContentColor.current) { inner() }
    }
    val interaction = remember { MutableInteractionSource() }
    val focus = showsFocus()
    val stacked = touch() && detail != null
    ListItem(
        selected = selected,
        onClick = onClick,
        modifier = modifier.touchInput(interaction, onClick, null),
        interactionSource = interaction,
        headlineContent = {
            bridged {
                PlayerText(
                    label,
                    style = PlayerTheme.type.label,
                    maxLines = if (stacked) 3 else 1,
                )
            }
        },
        supportingContent =
            detail
                ?.takeIf {
                    stacked
                }?.let { { bridged { PlayerText(it, style = PlayerTheme.type.caption) } } },
        leadingContent = {
            bridged {
                if (selected) {
                    Icon(PlayerIcons.Check, contentDescription = null, Modifier.size(20.dp))
                } else {
                    Spacer(Modifier.size(20.dp))
                }
            }
        },
        trailingContent =
            detail?.takeUnless { stacked }?.let {
                { bridged { PlayerText(it, style = PlayerTheme.type.caption, maxLines = 1) } }
            },
        shape = ListItemDefaults.shape(shape = Pill),
        colors =
            if (focus) {
                ListItemDefaults.colors(
                    containerColor = Color.Transparent,
                    contentColor = colors.onSurface,
                    focusedContainerColor = colors.inverseSurface,
                    focusedContentColor = colors.inverseOnSurface,
                    selectedContainerColor = Color.Transparent,
                    selectedContentColor = colors.onSurface,
                    focusedSelectedContainerColor = colors.inverseSurface,
                    focusedSelectedContentColor = colors.inverseOnSurface,
                )
            } else {
                // A finger gets Material's ripple and no focus fill.
                ListItemDefaults.colors(
                    containerColor = Color.Transparent,
                    contentColor = colors.onSurface,
                    focusedContainerColor = Color.Transparent,
                    focusedContentColor = colors.onSurface,
                    pressedContainerColor = Color.Transparent,
                    pressedContentColor = colors.onSurface,
                    selectedContainerColor = Color.Transparent,
                    selectedContentColor = colors.onSurface,
                    focusedSelectedContainerColor = Color.Transparent,
                    focusedSelectedContentColor = colors.onSurface,
                    pressedSelectedContainerColor = Color.Transparent,
                    pressedSelectedContentColor = colors.onSurface,
                )
            },
        scale = ListItemDefaults.scale(focusedScale = if (focus) FocusScale.ROW else 1f),
        glow = if (focus) ListItemDefaults.glow(focusedGlow = focusGlow()) else ListItemDefaults.glow(),
    )
}

/** Tabs that switch as focus moves along them, as on Google TV. [selectedTabModifier] lets a caller focus the open tab. */
@Composable
fun PlayerTabs(
    titles: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    selectedTabModifier: Modifier = Modifier,
) {
    TabRow(selectedTabIndex = selected, modifier = modifier) {
        titles.forEachIndexed { index, title ->
            val interaction = remember { MutableInteractionSource() }
            Tab(
                selected = index == selected,
                onFocus = { onSelect(index) },
                modifier =
                    (if (index == selected) selectedTabModifier else Modifier)
                        .touchInput(interaction, { onSelect(index) }, null),
                interactionSource = interaction,
            ) {
                CompositionLocalProvider(LocalContentColor provides TvLocalContentColor.current) {
                    PlayerText(
                        title,
                        Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        style = PlayerTheme.type.label,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
