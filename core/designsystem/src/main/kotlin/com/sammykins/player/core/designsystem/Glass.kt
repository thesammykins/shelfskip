@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package com.sammykins.player.core.designsystem

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource

internal sealed class GlassSource {
    val state = HazeState()

    class Still : GlassSource()

    class Live : GlassSource()
}

internal val LocalGlassSource = staticCompositionLocalOf<GlassSource?> { null }

/** Share the sharp source. Each panel's outline determines its own sampling radius. */
@Composable
internal fun Modifier.artworkSource(): Modifier = LocalGlassSource.current?.let { hazeSource(it.state) } ?: this

@Composable
internal fun Modifier.sample(
    source: GlassSource,
    shape: Shape,
): Modifier {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    val style =
        remember(shape, density, direction) {
            val ramp = with(density) { 36.dp.toPx() }
            val profile =
                if (Build.VERSION.SDK_INT >= 33) {
                    HazeProgressive.Brush(PanelRamp(shape, density, direction, ramp))
                } else {
                    // Android 12 supports multiple radii only for full-resolution linear gradients.
                    HazeProgressive.verticalGradient(endY = ramp, easing = { smooth(it, 0f, 1f) })
                }
            HazeBlurStyle {
                blurRadius(12.dp)
                noiseFactor(0f)
                progressive(profile)
            }
        }
    val mode = if (Build.VERSION.SDK_INT >= 33) HazePerformanceMode.Balanced else HazePerformanceMode.Quality
    return hazeBlur(HazeInput.Sources(source.state), style, performanceMode = mode)
}

@RequiresApi(33)
private class PanelRamp(
    private val shape: Shape,
    private val density: Density,
    private val direction: LayoutDirection,
    private val ramp: Float,
) : ShaderBrush() {
    private val shader = RuntimeShader(PANEL_RAMP)

    override fun createShader(size: Size): Shader {
        val outline = shape.createOutline(size, direction, density) as? Outline.Rounded
        shader.setFloatUniform("halfSize", size.width / 2, size.height / 2)
        shader.setFloatUniform("corner", outline?.roundRect?.topLeftCornerRadius?.x ?: 0f)
        shader.setFloatUniform("ramp", minOf(ramp, size.minDimension / 2))
        return shader
    }
}

// Haze multiplies its Gaussian radius by this alpha in both passes, before drawing the panel content.
private const val PANEL_RAMP = """
    uniform float2 halfSize;
    uniform float corner;
    uniform float ramp;
    half4 main(float2 p) {
        float2 q = abs(p - halfSize) - halfSize + corner;
        float inset = corner - length(max(q, float2(0.0))) - min(max(q.x, q.y), 0.0);
        return half4(smoothstep(0.0, max(ramp, 1.0), inset));
    }
"""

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
