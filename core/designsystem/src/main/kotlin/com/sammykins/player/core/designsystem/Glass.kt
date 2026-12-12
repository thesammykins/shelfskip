@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package com.sammykins.player.core.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource

internal sealed interface GlassSource {
    class Still(
        val layer: GraphicsLayer,
    ) : GlassSource {
        var origin by mutableStateOf(Offset.Zero)
    }

    class Live(
        val state: HazeState,
    ) : GlassSource
}

internal val LocalGlassSource = staticCompositionLocalOf<GlassSource?> { null }
private val Radius = 12.dp
private val LiveStyle =
    HazeBlurStyle {
        blurRadius(Radius)
        noiseFactor(0f)
    }

/** A still has one blurred layer shared by every panel, regardless of the number of orbiters. */
@Composable
internal fun Modifier.artworkSource(): Modifier =
    when (val source = LocalGlassSource.current) {
        null -> {
            this
        }

        is GlassSource.Live -> {
            hazeSource(source.state)
        }

        is GlassSource.Still -> {
            graphicsLayer()
                .onGloballyPositioned { source.origin = it.positionInRoot() }
                .drawWithContent {
                    source.layer.renderEffect = BlurEffect(Radius.toPx(), Radius.toPx())
                    source.layer.record { this@drawWithContent.drawContent() }
                    drawContent()
                }
        }
    }

@Composable
internal fun Modifier.sample(source: GlassSource): Modifier =
    when (source) {
        is GlassSource.Live -> {
            hazeBlur(HazeInput.Sources(source.state), LiveStyle)
        }

        is GlassSource.Still -> {
            var origin by remember { mutableStateOf(Offset.Zero) }
            onGloballyPositioned { origin = it.positionInRoot() }.drawWithContent {
                val offset = source.origin - origin
                translate(offset.x, offset.y) { drawLayer(source.layer) }
                drawContent()
            }
        }
    }

@Composable
internal fun Modifier.litEdge(
    color: Color,
    shape: Shape,
): Modifier {
    var focused by remember { mutableStateOf(false) }
    val sweep = remember { Animatable(1f) }
    val motion = PlayerTheme.effects<Float>()
    LaunchedEffect(focused) {
        if (focused) {
            sweep.snapTo(0f)
            sweep.animateTo(1f, motion)
        }
    }
    return onFocusChanged { focused = it.hasFocus }
        .focusGroup()
        .border(1.dp, Brush.verticalGradient(0f to color, 0.45f to Color.Transparent), shape)
        .drawWithContent {
            drawContent()
            if (focused && sweep.value > 0f && sweep.value < 1f) {
                val width = size.width * 0.20f
                val start = (size.width + width) * sweep.value - width
                drawRect(
                    Brush.horizontalGradient(
                        listOf(Color.Transparent, color.copy(alpha = 0.07f), Color.Transparent),
                        start,
                        start + width,
                    ),
                )
            }
        }
}
