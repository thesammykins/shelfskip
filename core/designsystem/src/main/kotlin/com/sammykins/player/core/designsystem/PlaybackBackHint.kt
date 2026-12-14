package com.sammykins.player.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.tappableElementIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** The physical edge and screen coordinate Android reported for a completed Back gesture. */
class BackSwipe(
    val fromLeft: Boolean,
    val y: Float,
)

/** Insets locate the button bar, never the individual buttons or their order. */
@Composable
private fun buttonBar(): Alignment? {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val bars = WindowInsets.navigationBarsIgnoringVisibility
    val taps = WindowInsets.tappableElementIgnoringVisibility
    val gestures = WindowInsets.systemGestures
    return when {
        gestures.getLeft(density, direction) > 0 && gestures.getRight(density, direction) > 0 -> null
        bars.getLeft(density, direction) > 0 && taps.getLeft(density, direction) > 0 -> AbsoluteAlignment.CenterLeft
        bars.getRight(density, direction) > 0 && taps.getRight(density, direction) > 0 -> AbsoluteAlignment.CenterRight
        bars.getBottom(density) > 0 && taps.getBottom(density) > 0 -> Alignment.BottomCenter
        else -> null
    }
}

/** A non-interactive live region. Taps pass through to the film, including taps on the hint. */
@Composable
fun PlaybackBackHint(
    swipe: BackSwipe?,
    first: Boolean,
    progress: () -> Float,
    modifier: Modifier = Modifier,
) {
    val bar = if (swipe == null) buttonBar() else null
    val message =
        when {
            swipe != null -> "Swipe again to exit"
            bar != null -> "Tap Back again to exit"
            else -> "Back again to exit"
        }
    var top by remember { mutableIntStateOf(0) }
    val placement =
        if (swipe == null) {
            bar ?: Alignment.TopCenter
        } else {
            Alignment { size, space, _ ->
                val x = if (swipe.fromLeft) 0 else space.width - size.width
                val y = (swipe.y - top - size.height / 2).roundToInt().coerceIn(0, space.height - size.height)
                IntOffset(x, y)
            }
        }
    val insets =
        WindowInsets.safeDrawing
            .union(WindowInsets.navigationBarsIgnoringVisibility)
            .union(WindowInsets.mandatorySystemGestures)
    Box(
        modifier.fillMaxSize().windowInsetsPadding(insets).onGloballyPositioned {
            if (swipe != null) top = it.positionOnScreen().y.roundToInt()
        },
        contentAlignment = placement,
    ) {
        val colors = MaterialTheme.colorScheme
        val background = colors.surfaceContainerHigh
        val tail = if (first && swipe != null) Modifier.tail(swipe.fromLeft, background) else Modifier
        Row(
            Modifier
                .widthIn(max = 480.dp)
                .then(tail)
                .background(background, if (first) RoundedCornerShape(24.dp) else Pill)
                .padding(
                    start = if (first) 14.dp else 11.dp,
                    end = 18.dp,
                    top = if (first) 14.dp else 9.dp,
                    bottom = if (first) 14.dp else 9.dp,
                ).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (first) 12.dp else 10.dp),
        ) {
            val stroke = Stroke(with(LocalDensity.current) { 2.5.dp.toPx() }, cap = StrokeCap.Round)
            Box(
                Modifier.size(if (first) 40.dp else 32.dp).clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                CircularWavyProgressIndicator(
                    progress = progress,
                    modifier = Modifier.fillMaxSize(),
                    trackColor = colors.primary.copy(alpha = 0.24f),
                    stroke = stroke,
                    trackStroke = stroke,
                    wavelength = 12.dp,
                    amplitude = { 1f },
                    waveSpeed = 0.dp,
                )
                val direction = if (swipe?.fromLeft == true) -1f else 1f
                Icon(
                    if (swipe == null) PlayerIcons.Clock else PlayerIcons.Back,
                    contentDescription = null,
                    modifier = Modifier.size(if (first) 21.dp else 17.dp).scale(direction, 1f),
                    tint = colors.primary,
                )
            }
            Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                PlayerText(
                    message,
                    style = if (first) PlayerTheme.type.title else PlayerTheme.type.label,
                    color = colors.onSurface,
                )
                if (first) PlayerText("Back closes one menu at a time.", color = colors.onSurfaceVariant)
            }
        }
    }
}

private fun Modifier.tail(
    left: Boolean,
    color: Color,
): Modifier =
    absolutePadding(left = if (left) 12.dp else 0.dp, right = if (left) 0.dp else 12.dp)
        .drawWithCache {
            val x = if (left) 0f else size.width
            val y = size.height / 2
            val dx = if (left) -12.dp.toPx() else 12.dp.toPx()
            val dy = 15.dp.toPx()
            val path =
                Path().apply {
                    moveTo(x, y - dy)
                    cubicTo(x, y - dy / 2, x + dx, y - dy / 3, x + dx, y)
                    cubicTo(x + dx, y + dy / 3, x, y + dy / 2, x, y + dy)
                    close()
                }
            onDrawBehind { drawPath(path, color) }
        }
