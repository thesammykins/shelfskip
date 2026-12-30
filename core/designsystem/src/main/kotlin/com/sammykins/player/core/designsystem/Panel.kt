package com.sammykins.player.core.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp

/** What a panel sits over. The Glass theme blurs artwork and only tints over video; Material draws both alike. */
enum class PanelOver { Artwork, Video }

/** How far a panel lifts from what is behind it, as Material's tonal surface containers. */
enum class PanelLevel { Default, High }

/** Default for sheets and docks, Floating for the Floating layout's media panel, Pill for toolbars. */
enum class PanelShape { Default, Floating, Pill }

/**
 * The one panel every screen uses. The theme decides how it is drawn: in Material, the default, it
 * is an opaque tonal surface container from the poster's scheme with no custom styling.
 */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    over: PanelOver = PanelOver.Artwork,
    level: PanelLevel = PanelLevel.Default,
    shape: PanelShape = PanelShape.Default,
    content: @Composable () -> Unit,
) {
    if (LocalPanelHost.current) {
        CompositionLocalProvider(LocalPanelHost provides false) {
            Box(modifier, propagateMinConstraints = true) { content() }
        }
        return
    }
    val colors = MaterialTheme.colorScheme
    val tonal =
        when (level) {
            PanelLevel.Default -> colors.surfaceContainer
            PanelLevel.High -> colors.surfaceContainerHigh
        }
    val outline = shape.toShape()
    val source = if (over == PanelOver.Artwork) LocalGlassSource.current else null
    val glass = LocalGlass.current && (source != null || over == PanelOver.Video)
    val profile = LocalDisplayProfile.current
    Surface(
        modifier =
            if (glass) {
                val clipped = modifier.clip(outline)
                val backdrop = if (source == null) clipped else clipped.sample(source, outline)
                backdrop.litEdge(colors.onSurface.copy(alpha = profile.edgeAlpha), outline)
            } else {
                modifier
            },
        shape = outline,
        color = if (glass) glassTint(tonal) else tonal,
        contentColor = colors.onSurface,
        content = content,
    )
}

@Composable
@ReadOnlyComposable
internal fun PanelShape.toShape(): Shape =
    when (this) {
        PanelShape.Default -> MaterialTheme.shapes.largeIncreased
        PanelShape.Floating -> MaterialTheme.shapes.extraLargeIncreased
        PanelShape.Pill -> Pill
    }

/** How opaque the Glass tint is on each display, so text keeps its contrast over any picture. */
internal val DisplayProfile.tintAlpha: Float
    get() =
        when (this) {
            DisplayProfile.Tv -> 0.76f
            DisplayProfile.Projector -> 0.86f
            DisplayProfile.Glasses -> 0.80f
        }

internal val DisplayProfile.edgeAlpha: Float
    get() =
        when (this) {
            DisplayProfile.Tv -> 0.28f
            DisplayProfile.Projector -> 0.40f
            DisplayProfile.Glasses -> 0.22f
        }

/** The Glass theme's tint over [tonal]: a touch of the poster's primary, partly see-through. */
@Composable
@ReadOnlyComposable
internal fun glassTint(tonal: Color): Color =
    lerp(tonal, MaterialTheme.colorScheme.primary, 0.05f).copy(alpha = LocalDisplayProfile.current.tintAlpha)
