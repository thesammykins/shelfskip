@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package com.sammykins.player.core.designsystem

import android.os.Build
import android.util.LruCache
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import com.materialkolor.PaletteStyle
import com.materialkolor.material3.dynamicColorScheme
import androidx.tv.material3.MaterialTheme as TvMaterialTheme
import androidx.tv.material3.Shapes as TvShapes
import androidx.tv.material3.darkColorScheme as tvDarkColorScheme

/** The seed used until a screen supplies a poster's colour. */
internal val DefaultSeed = Color(0xFF5B6CB2)

/** Google Sans Flex with width, roundness and slant fixed at their defaults (see GOOGLE-SANS-FLEX-OFL.txt). */
private val GoogleSansFlex =
    FontFamily(
        listOf(400, 500, 600, 700, 800).map { weight ->
            Font(
                resId = R.font.google_sans_flex,
                weight = FontWeight(weight),
                variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
            )
        },
    )

private val MaterialTypography = Typography(fontFamily = GoogleSansFlex)

internal val LocalDisplayProfile = staticCompositionLocalOf { DisplayProfile.Tv }
internal val LocalLayout = staticCompositionLocalOf { Layout.Backdrop }
internal val LocalGlass = staticCompositionLocalOf { false }
internal val LocalLiveBlur = staticCompositionLocalOf { false }
internal val LocalRowBleed = staticCompositionLocalOf { 0.dp }
internal val LocalPlaybackActive = staticCompositionLocalOf { false }
private val LocalFeedback = staticCompositionLocalOf<Feedback> { error("Feedback requires PlayerTheme") }
internal val LocalMotion = staticCompositionLocalOf { true }

/** The outline a [RowGroup] gives the [WideRow] inside it. */
internal val LocalRowShape = staticCompositionLocalOf<Shape?> { null }

/** Whether requests here fill Home, whose artwork the "Home only" choice still saves. */
internal val LocalHomeArtwork = staticCompositionLocalOf { false }
internal val LocalPendingArtwork = staticCompositionLocalOf<PendingArtwork?> { null }
internal val LocalBackground = staticCompositionLocalOf<PosterBackground?> { null }

enum class PanelTheme { Material, Glass }

enum class PosterBackground { Grain, Frosted }

private val LocalPlayerColors = staticCompositionLocalOf { schemeFor(DefaultSeed).toPlayerColors() }

/**
 * The app's root theme. `app` resolves the display profile and layout from Settings and the
 * attached display, and the [input] from the device, and passes them here; features never read them.
 */
@Composable
fun PlayerTheme(
    profile: DisplayProfile = DisplayProfile.Tv,
    layout: Layout = Layout.Backdrop,
    panelTheme: PanelTheme = PanelTheme.Material,
    reduceTransparency: Boolean = false,
    allowLiveBlur: Boolean = false,
    input: Input = Input.Remote,
    playbackActive: Boolean = false,
    background: PosterBackground? = PosterBackground.Grain,
    /** Set on a headset, whose system gives a page no way back. */
    backButton: Boolean = false,
    content: @Composable () -> Unit,
) {
    val motion = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor != 0f
    CompositionLocalProvider(
        LocalInput provides input,
        LocalBackButton provides backButton,
        LocalPlaybackActive provides playbackActive,
        LocalFeedback provides rememberFeedback(input, playbackActive, motion),
        LocalMotion provides motion,
        LocalDisplayProfile provides profile,
        LocalBackground provides background.takeUnless { profile == DisplayProfile.Glasses },
        LocalLayout provides layout,
        LocalGlass provides (panelTheme == PanelTheme.Glass && !reduceTransparency && Build.VERSION.SDK_INT >= 31),
        LocalLiveBlur provides allowLiveBlur,
        LocalBringIntoViewSpec provides wholePixels(),
    ) {
        FeedbackWindow { PosterTheme(seed = null, content = content) }
    }
}

/** Apply one scheme per poster so only the backdrop redraws during the fade. */
@Composable
internal fun PosterTheme(
    seed: Color?,
    content: @Composable () -> Unit,
) {
    val scheme = remember(seed) { schemeFor(seed ?: DefaultSeed) }
    MaterialExpressiveTheme(
        colorScheme = scheme,
        motionScheme = MotionScheme.expressive(),
        typography = MaterialTypography,
    ) {
        // TV focus comes from tv-material surfaces, which read their own theme: fill it from the same tokens.
        val shapes = MaterialTheme.shapes
        TvMaterialTheme(
            colorScheme = remember(scheme) { scheme.toTv() },
            shapes =
                remember(
                    shapes,
                ) { TvShapes(shapes.extraSmall, shapes.small, shapes.medium, shapes.large, shapes.extraLarge) },
        ) {
            CompositionLocalProvider(
                LocalPlayerColors provides remember(scheme) { scheme.toPlayerColors() },
                content = content,
            )
        }
    }
}

// Content keeps the poster's hue in primary, which is what Material recommends for image-based colour.
private val posterSchemes =
    object : LruCache<Color, ColorScheme>(16) {
        override fun create(key: Color) =
            dynamicColorScheme(seedColor = key, isDark = true, style = PaletteStyle.Content)
    }

internal fun schemeFor(seed: Color): ColorScheme = checkNotNull(posterSchemes.get(seed))

private fun ColorScheme.toTv() =
    tvDarkColorScheme(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = onPrimaryContainer,
        inversePrimary = inversePrimary,
        secondary = secondary,
        onSecondary = onSecondary,
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = onSecondaryContainer,
        tertiary = tertiary,
        onTertiary = onTertiary,
        tertiaryContainer = tertiaryContainer,
        onTertiaryContainer = onTertiaryContainer,
        background = background,
        onBackground = onBackground,
        surface = surface,
        onSurface = onSurface,
        surfaceVariant = surfaceVariant,
        onSurfaceVariant = onSurfaceVariant,
        inverseSurface = inverseSurface,
        inverseOnSurface = inverseOnSurface,
        error = error,
        onError = onError,
        errorContainer = errorContainer,
        onErrorContainer = onErrorContainer,
        border = outline,
        borderVariant = outlineVariant,
        scrim = scrim,
    )

/** The colour roles features may use. They come from the current poster's scheme. */
@Immutable
class PlayerColors internal constructor(
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val surface: Color,
    val onSurface: Color,
    val onSurfaceVariant: Color,
    val surfaceContainerLow: Color,
    val surfaceContainer: Color,
    val surfaceContainerHigh: Color,
    val outline: Color,
    val outlineVariant: Color,
    val error: Color,
)

private fun ColorScheme.toPlayerColors() =
    PlayerColors(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = primaryContainer,
        onPrimaryContainer = onPrimaryContainer,
        secondaryContainer = secondaryContainer,
        onSecondaryContainer = onSecondaryContainer,
        surface = surface,
        onSurface = onSurface,
        onSurfaceVariant = onSurfaceVariant,
        surfaceContainerLow = surfaceContainerLow,
        surfaceContainer = surfaceContainer,
        surfaceContainerHigh = surfaceContainerHigh,
        outline = outline,
        outlineVariant = outlineVariant,
        error = error,
    )

/** Text roles. Titles and primary actions use Material's emphasised styles. */
@Immutable
class PlayerType internal constructor(
    val feature: TextStyle,
    val hero: TextStyle,
    val headline: TextStyle,
    val shelf: TextStyle,
    val title: TextStyle,
    val bodyLarge: TextStyle,
    val body: TextStyle,
    val label: TextStyle,
    val readout: TextStyle,
    val caption: TextStyle,
)

private val PlayerTypeScale =
    with(MaterialTypography) {
        PlayerType(
            feature = displayMediumEmphasized,
            hero = displaySmallEmphasized,
            headline = headlineSmallEmphasized,
            shelf = titleLargeEmphasized,
            title = titleMediumEmphasized,
            bodyLarge = bodyLarge,
            body = bodyMedium,
            label = labelLargeEmphasized,
            readout = labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
            caption = labelMedium,
        )
    }

internal val LocalPopover = staticCompositionLocalOf { false }

private val RemotePopoverType =
    with(MaterialTypography) {
        PlayerType(
            feature = displayMediumEmphasized,
            hero = displaySmallEmphasized,
            headline = headlineLargeEmphasized,
            shelf = headlineMediumEmphasized,
            title = titleLargeEmphasized,
            bodyLarge = titleLarge,
            body = bodyLarge.copy(fontSize = 20.sp, lineHeight = 28.sp),
            label = labelLargeEmphasized.copy(fontSize = 20.sp, lineHeight = 28.sp),
            readout = titleLargeEmphasized.copy(fontFeatureSettings = "tnum"),
            caption = bodyLarge,
        )
    }

/** Read-only access to the theme for features, which never import Material. */
object PlayerTheme {
    val colors: PlayerColors
        @Composable @ReadOnlyComposable
        get() = LocalPlayerColors.current

    val feedback: Feedback
        @Composable @ReadOnlyComposable
        get() = LocalFeedback.current

    val motionEnabled: Boolean
        @Composable @ReadOnlyComposable
        get() = LocalMotion.current

    val hasPosterBackground: Boolean
        @Composable @ReadOnlyComposable
        get() = LocalBackground.current != null

    val type: PlayerType
        @Composable @ReadOnlyComposable
        get() = if (LocalPopover.current && !touch()) RemotePopoverType else PlayerTypeScale

    /** Fast spatial spring: focus and shape changes. */
    @Composable
    fun <T> fastSpatial(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.fastSpatialSpec()

    /** Default spatial spring: rails and panels moving or resizing. */
    @Composable
    fun <T> defaultSpatial(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.defaultSpatialSpec()

    /** Effects spring: colour and opacity, which never overshoot. */
    @Composable
    fun <T> effects(): FiniteAnimationSpec<T> = MaterialTheme.motionScheme.defaultEffectsSpec()
}

/**
 * Text in the theme's font. Its colour follows the surface it sits on unless [color] is given.
 * With [marquee] on, one line that doesn't fit scrolls slowly round instead of ending in an ellipsis.
 */
@Composable
fun PlayerText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = PlayerTheme.type.body,
    color: Color = Color.Unspecified,
    maxLines: Int = Int.MAX_VALUE,
    marquee: Boolean = false,
    /** Whether the text was cut short. A [marquee] never is. */
    onOverflow: ((Boolean) -> Unit)? = null,
) {
    val scroll = marquee && LocalMotion.current
    Text(
        text = text,
        modifier =
            if (scroll) {
                modifier.basicMarquee(
                    iterations = 2,
                    initialDelayMillis = 1_000,
                    repeatDelayMillis = 1_500,
                    spacing = MarqueeSpacing.fractionOfContainer(1f / 4),
                    velocity = 40.dp,
                )
            } else {
                modifier
            },
        style = style,
        color = color.takeOrElse { LocalContentColor.current },
        maxLines = if (marquee) 1 else maxLines,
        overflow = if (scroll) TextOverflow.Clip else TextOverflow.Ellipsis,
        onTextLayout = { layout -> if (!marquee) onOverflow?.invoke(layout.hasVisualOverflow) },
    )
}

/** Fills the screen with the theme's background. */
@Composable
fun PlayerBackground(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit = {},
) {
    val dark = LocalDisplayProfile.current == DisplayProfile.Glasses
    val base = if (dark) Color.Black else MaterialTheme.colorScheme.background
    val still = rememberStillPoster(base)
    Box(modifier.fillMaxSize()) {
        val surface = if (LocalGlassSource.current is GlassSource.Still) Modifier.artworkSource() else Modifier
        if (still == null) {
            Box(surface.matchParentSize().background(base)) { PosterSurface() }
        } else {
            Box(
                surface
                    .matchParentSize()
                    .onGloballyPositioned {
                        still.bounds = Rect(it.positionInRoot(), it.size.toSize())
                    }.drawWithCache {
                        val brush = ShaderBrush(still.shader)
                        onDrawBehind { drawRect(brush) }
                    },
            )
        }
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.onBackground,
            LocalStillPoster provides still,
            content = content,
        )
    }
}
