package com.sammykins.player.core.designsystem

import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.focused
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.requestFocus
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Tab
import androidx.tv.material3.TabRow
import androidx.tv.material3.LocalContentColor as TvLocalContentColor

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
    onCancelPick: () -> Unit = {},
    scrubKey: Int = 0,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    // On a touch screen a tap jumps to its spot and a drag scrubs along, reported through [onPick].
    val pick by rememberUpdatedState(onPick)
    val cancelPick by rememberUpdatedState(onCancelPick)
    val at = shown.coerceIn(0f, 1f)
    val slider: SemanticsPropertyReceiver.() -> Unit = {
        contentDescription = "Playback position"
        progressBarRangeInfo = ProgressBarRangeInfo(at, 0f..1f)
        if (onPick != null) {
            setProgress { fraction ->
                pick?.invoke(fraction.coerceIn(0f, 1f), true)
                true
            }
        }
    }
    val focused by interaction.collectIsFocusedAsState()
    val requester = remember { FocusRequester() }
    val context = LocalContext.current
    val accessibility = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    val touchPick =
        if (touch() && onPick != null) {
            Modifier
                .clearAndSetSemantics(slider)
                .pointerInput(Unit) {
                    detectTapGestures {
                        // A TalkBack double-tap arrives as a tap on the middle of the bar, not on a spot the viewer
                        // chose. Its swipes seek through setProgress instead.
                        if (accessibility?.isTouchExplorationEnabled != true) {
                            pick?.invoke((it.x / size.width).coerceIn(0f, 1f), true)
                        }
                    }
                }.pointerInput(scrubKey) {
                    var at = 0f
                    detectHorizontalDragGestures(
                        onDragStart = {
                            at = (it.x / size.width).coerceIn(0f, 1f)
                            pick?.invoke(at, false)
                        },
                        onDragEnd = { pick?.invoke(at, true) },
                        onDragCancel = { cancelPick() },
                    ) { change, _ ->
                        change.consume()
                        at = (change.position.x / size.width).coerceIn(0f, 1f)
                        pick?.invoke(at, false)
                    }
                }
        } else {
            // TV Material's surface holds an empty node. Compose would then move the name to a node that can't take
            // focus, so state everything a remote needs on this one.
            Modifier.focusRequester(requester).clearAndSetSemantics {
                slider()
                this.focused = focused
                requestFocus { requester.requestFocus() }
                onClick {
                    onClick()
                    true
                }
            }
        }
    val active = focused || preview != null
    val width by animateDpAsState(if (active) 6.dp else 4.dp, PlayerTheme.fastSpatial(), label = "stroke")
    val knob by animateFloatAsState(if (active) 1f else 0f, PlayerTheme.fastSpatial(), label = "knob")
    val stroke = Stroke(with(LocalDensity.current) { width.toPx() }, cap = StrokeCap.Round)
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
                // Time advances to the right, like the seek keys and touch coordinates.
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    LinearWavyProgressIndicator(
                        progress = { at },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(TimelineHeight)
                                .align(Alignment.Center)
                                .clearAndSetSemantics {},
                        color = colors.primary,
                        trackColor = Color.Transparent,
                        stroke = stroke,
                        trackStroke = stroke,
                        stopSize = 0.dp,
                        amplitude = { if (playing) 1f else 0f },
                        waveSpeed = if (playing && LocalMotion.current) 40.dp else 0.dp,
                    )
                }
            }
            if (preview != null) {
                // In a short landscape window the frame reaches the same height as Close and Lock.
                Box(Modifier.padding(horizontal = if (touch()) 48.dp else 0.dp)) { preview() }
            }
        },
        // Draw outside the clipped surface so the playhead stays round at both ends.
        modifier =
            modifier.drawWithContent {
                drawContent()
                val y = center.y
                val gap = 4.dp.toPx()
                val radius = stroke.width / 2
                val end = size.width - radius
                val track = colors.onSurface.copy(alpha = 0.55f)
                var start = at * size.width + radius + minOf(at * size.width, gap)
                val inset = radius + gap / 2
                for (mark in marks) {
                    val x = mark * size.width
                    if (x - inset > start && x + inset < end) {
                        drawLine(track, Offset(start, y), Offset(x - inset, y), stroke.width, StrokeCap.Round)
                        start = x + inset
                    }
                }
                if (start < end) drawLine(track, Offset(start, y), Offset(end, y), stroke.width, StrokeCap.Round)
                if (preview != null) {
                    val origin = Offset(playback.coerceIn(0f, 1f) * size.width, y)
                    drawCircle(colors.surface, 8.dp.toPx(), origin)
                    drawCircle(colors.onSurface, 6.dp.toPx(), origin, style = Stroke(2.dp.toPx()))
                }
                if (knob > 0f) {
                    val head = Offset(at * size.width, y)
                    drawCircle(colors.primary.copy(alpha = 0.35f * knob), 14.dp.toPx() * knob, head)
                    drawCircle(colors.inverseSurface, 8.dp.toPx() * knob, head)
                }
            },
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
 * Where a skip landed, for a moment while the dock stays hidden. It takes no focus. It sits where the dock's
 * timeline does, so opening the dock doesn't move it and a skip button fits below.
 */
@Composable
fun SkipTimeline(
    position: Long,
    duration: Long,
    playing: Boolean,
    marks: List<Float>,
    modifier: Modifier = Modifier,
    start: String = time(position),
    end: String = "${time(duration - position + 999)} left",
) {
    val at = position.toFloat() / duration.coerceAtLeast(1)
    Column(modifier.padding(bottom = 76.dp).clearAndSetSemantics {}) {
        // An empty preview keeps the playhead showing without focus.
        Timeline(at, at, playing, marks, {}, Modifier.fillMaxWidth().focusProperties { canFocus = false }, preview = {})
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            PlayerText(start, style = PlayerTheme.type.readout)
            PlayerText(end, style = PlayerTheme.type.readout)
        }
    }
}

/** Keep the time even if there’s no frame or the chapter name doesn't fit beside it. */
@Composable
fun ScrubPreview(
    position: Long,
    caption: String?,
    modifier: Modifier = Modifier,
    image: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.large
    val height =
        with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.height
                .toDp()
        }
    val width = minOf(288.dp, height * 0.55f)
    val frame = if (image == null) Modifier else Modifier.width(width).aspectRatio(16f / 9f)
    Box(
        modifier
            .then(frame)
            .clip(shape)
            .background(Color.Black)
            .border(2.dp, colors.inverseSurface, shape),
        contentAlignment = Alignment.BottomStart,
    ) {
        image?.invoke()
        val shade =
            if (image == null) {
                Modifier
            } else {
                Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.5f to Color.Black.copy(alpha = 0.65f),
                            1f to Color.Black.copy(alpha = 0.9f),
                        ),
                    ).padding(top = 20.dp)
            }
        FlowRow(
            shade.padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            maxLines = 1,
        ) {
            PlayerText(time(position), style = PlayerTheme.type.readout, color = Color.White, maxLines = 1)
            if (caption != null) {
                PlayerText(
                    caption,
                    Modifier.align(Alignment.CenterVertically),
                    PlayerTheme.type.caption,
                    Color.White,
                    maxLines = 1,
                )
            }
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
            Row(
                modifier = if (touch()) Modifier.actionScroll() else Modifier,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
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
    contentDescription: String? = if (label == null) icon.name else null,
    cue: Cue = Cue.Open,
) {
    val colors = MaterialTheme.colorScheme
    ClickSurface(
        onClick = onClick,
        cue = cue,
        modifier =
            (if (label == null) modifier.size(48.dp) else modifier.height(48.dp)).semantics { role = Role.Button },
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
                Icon(icon, contentDescription, Modifier.size(22.dp))
                if (label != null) {
                    // A full spoken name replaces the short visual label, including when the label is ellipsized.
                    PlayerText(
                        label,
                        if (contentDescription != null) Modifier.clearAndSetSemantics {} else Modifier,
                        style = PlayerTheme.type.label,
                        maxLines = 1,
                    )
                }
            }
        }
    }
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
