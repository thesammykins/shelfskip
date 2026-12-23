@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package com.sammykins.player.core.designsystem

import android.graphics.Bitmap
import android.os.Build
import android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toIntSize
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

internal val HeroCorner = 30.dp

// Half the edge colour is left at Spread, and none at twice that.
private val Spread = 140.dp

// The colours are worked out on a grid this coarse, then smoothed as they're drawn.
private const val CELL_DP = 4f

// More than any status bar and margin above the hero.
private val Above = 96.dp

internal val LocalHeroEdges = compositionLocalOf<HeroEdges?> { null }

/** What a [DetailHero] tells the page behind it, so the background can carry on from the picture's outline. */
@Stable
internal class HeroEdges {
    /** A small copy of the artwork, once the full one shows. */
    var picture by mutableStateOf<ImageBitmap?>(null)

    /** Height of the words at the foot of the hero, in pixels. The shade behind them follows it. */
    var words by mutableIntStateOf(0)
    var page: LayoutCoordinates? = null
    var pageWidth by mutableIntStateOf(0)
    var bounds by mutableStateOf(Rect.Zero)
        private set

    fun place(hero: LayoutCoordinates) {
        val page = page?.takeIf { it.isAttached } ?: return
        bounds = page.localBoundingBoxOf(hero, clipBounds = false)
    }
}

/**
 * Darkens the artwork under a hero's words. It draws in dp, so the small copy the edges are sampled from
 * gets the same shade as the hero.
 */
internal fun DrawScope.heroShade(
    words: Dp,
    compact: Boolean,
    profile: DisplayProfile,
) {
    // A projector washes out dark tones, so its shade is deeper.
    fun ink(alpha: Float) =
        Color(0xFF08080C).copy(alpha = if (profile == DisplayProfile.Projector) 1f - (1f - alpha).pow(1.6f) else alpha)
    if (profile.backdropBrightness < 1f) drawRect(Color.Black.copy(alpha = 1f - profile.backdropBrightness))
    val top = size.height - words.toPx()
    val rise = (if (compact) 140.dp else 100.dp).toPx()
    val start = top - rise
    val at = (rise / (size.height - start)).coerceIn(0f, 1f)
    drawRect(
        Brush.verticalGradient(
            0f to ink(0f),
            at to ink(if (compact) 0.72f else 0.4f),
            1f to ink(if (compact) 0.84f else 0.66f),
            startY = start,
            endY = size.height,
        ),
    )
    if (compact) return
    // Wide heroes hold their words in the first 534 dp.
    drawRect(
        Brush.horizontalGradient(
            0f to ink(0.76f),
            0.73f to ink(0.6f),
            1f to ink(0f),
            startX = 0f,
            endX = 734.dp.toPx(),
        ),
    )
}

private class Halo(
    val image: ImageBitmap,
    /** From the hero's top left corner to the image's, in cells. */
    val left: Int,
    val top: Int,
    /** A cell in pixels. */
    val cell: Size,
    /** Brightness of each row, from 0 to 1. */
    private val rows: FloatArray,
) {
    val size get() = Size(image.width * cell.width, image.height * cell.height)

    fun brightness(belowHeroTop: Float) = rows.getOrElse((belowHeroTop / cell.height + top).toInt()) { 0f }
}

/**
 * Carries the colours along the hero's outline out into the page's background, so a sharp picture has no
 * visible edge. It draws behind the page because a scrolling list clips whatever its items draw outside it.
 */
@Composable
internal fun HeroHalo(edges: HeroEdges) {
    val background = LocalBackground.current ?: return
    val profile = LocalDisplayProfile.current
    val compact = touch() && compactWidth()
    val density = LocalDensity.current
    var halo by remember(edges) { mutableStateOf<Halo?>(null) }
    val card by remember(edges) {
        derivedStateOf { edges.bounds.left.roundToInt() to edges.bounds.size.toIntSize() }
    }
    val picture = edges.picture
    val words = edges.words
    val (left, hero) = card
    val pageWidth = edges.pageWidth
    LaunchedEffect(picture, words, card, pageWidth, compact, profile, density.density) {
        halo =
            if (picture == null || hero.width <= 0 || hero.height <= 0) {
                null
            } else {
                withContext(Dispatchers.Default) {
                    val sides = IntSize(left, pageWidth - left - hero.width)
                    matchEdges(picture, hero, sides, density.density) {
                        heroShade((words / density.density).dp, compact, profile)
                    }
                }
            }
    }
    val shown = halo ?: return
    val fade = remember(edges) { Animatable(0f) }
    val effects = PlayerTheme.effects<Float>()
    LaunchedEffect(fade) { fade.animateTo(1f, effects) }
    val spread = with(density) { Spread.toPx() }

    // The list drops a hero that has scrolled away, so its last position goes stale. Be gone by then.
    fun alpha() = fade.value * (edges.bounds.bottom / spread).coerceIn(0f, 1f)
    if (touch()) {
        val bar = WindowInsets.statusBars.getTop(density)
        val bright by remember(edges, shown, bar) {
            derivedStateOf { bar > 0 && shown.brightness(bar / 2f - edges.bounds.top) * alpha() > 0.5f }
        }
        DarkStatusIcons(bright)
    }
    val grain = background == PosterBackground.Grain
    Box(
        Modifier
            .fillMaxSize()
            .wrapContentSize(Alignment.TopStart, unbounded = true)
            .graphicsLayer {
                translationX = edges.bounds.left - shown.left * shown.cell.width
                translationY = edges.bounds.top - shown.top * shown.cell.height
                this.alpha = alpha()
                // Scrolling moves the finished layer without drawing the colours and grain again.
                compositingStrategy = CompositingStrategy.Offscreen
            }.size(with(density) { shown.size.toDpSize() })
            .drawBehind {
                drawImage(shown.image, dstSize = size.toIntSize())
                if (grain) {
                    drawGrain()
                    drawImage(shown.image, dstSize = size.toIntSize(), blendMode = BlendMode.DstIn)
                }
            },
    )
}

/** The app is dark everywhere else, so leaving the page always goes back to light icons. */
@Composable
private fun DarkStatusIcons(dark: Boolean) {
    if (Build.VERSION.SDK_INT < 30) return
    val view = LocalView.current
    LifecycleResumeEffect(view, dark) {
        val controller = view.windowInsetsController
        if (dark) controller?.setSystemBarsAppearance(APPEARANCE_LIGHT_STATUS_BARS, APPEARANCE_LIGHT_STATUS_BARS)
        onPauseOrDispose { if (dark) controller?.setSystemBarsAppearance(0, APPEARANCE_LIGHT_STATUS_BARS) }
    }
}

private fun matchEdges(
    picture: ImageBitmap,
    hero: IntSize,
    /** Room beside the hero at its left and right, in pixels. */
    sides: IntSize,
    density: Float,
    shade: DrawScope.() -> Unit,
): Halo {
    val width = (hero.width / density / CELL_DP).roundToInt().coerceAtLeast(2)
    val height = (hero.height / density / CELL_DP).roundToInt().coerceAtLeast(2)
    val cell = Size(hero.width / width.toFloat(), hero.height / height.toFloat())
    val card = ImageBitmap(width, height)
    val small = Size(width.toFloat(), height.toFloat())
    CanvasDrawScope().draw(Density(1 / CELL_DP), LayoutDirection.Ltr, Canvas(card), small) {
        // The same centred crop as the artwork.
        val scale = min(picture.width / size.width, picture.height / size.height)
        val crop = Size(size.width * scale, size.height * scale).toIntSize()
        val offset = IntOffset((picture.width - crop.width) / 2, (picture.height - crop.height) / 2)
        drawImage(picture, srcOffset = offset, srcSize = crop, dstSize = IntSize(width, height))
        shade()
    }
    val pixels = IntArray(width * height)
    card.asAndroidBitmap().getPixels(pixels, 0, width, 0, 0, width, height)

    val corner = HeroCorner.value / CELL_DP
    val outline = outline(width, height, corner)
    val count = outline.size / 2
    val red = FloatArray(count)
    val green = FloatArray(count)
    val blue = FloatArray(count)
    for (i in 0 until count) {
        val x = outline[2 * i].toInt().coerceIn(0, width - 1)
        val y = outline[2 * i + 1].toInt().coerceIn(0, height - 1)
        val pixel = pixels[y * width + x]
        red[i] = (pixel shr 16 and 255).toFloat()
        green[i] = (pixel shr 8 and 255).toFloat()
        blue[i] = (pixel and 255).toFloat()
    }

    val reach = 2 * Spread.value / CELL_DP
    val left = min(reach, sides.width / cell.width).coerceAtLeast(0f).let(::ceil).toInt()
    val right = min(reach, sides.height / cell.width).coerceAtLeast(0f).let(::ceil).toInt()
    val top = ceil(Above.value / CELL_DP).toInt()
    val outWidth = left + width + right
    val outHeight = top + height + ceil(reach).toInt()
    val out = IntArray(outWidth * outHeight)
    val rows = FloatArray(outHeight)
    for (row in 0 until outHeight) {
        var light = 0f
        for (col in 0 until outWidth) {
            val x = col - left + 0.5f
            val y = row - top + 0.5f
            // Distance outside the rounded outline.
            val dx = abs(x - width / 2f) - width / 2f + corner
            val dy = abs(y - height / 2f) - height / 2f + corner
            val distance = hypot(max(dx, 0f), max(dy, 0f)) + min(max(dx, dy), 0f) - corner
            if (distance >= reach) continue
            var r = 0f
            var g = 0f
            var b = 0f
            var a = 1f
            if (distance <= 0f) {
                // Under the hero. It shows behind the status bar while the hero scrolls away.
                val pixel = pixels[(row - top) * width + col - left]
                r = (pixel shr 16 and 255).toFloat()
                g = (pixel shr 8 and 255).toFloat()
                b = (pixel and 255).toFloat()
            } else {
                var total = 0f
                for (i in 0 until count) {
                    val ex = x - outline[2 * i]
                    val ey = y - outline[2 * i + 1]
                    val square = ex * ex + ey * ey + 0.85f
                    val weight = 1 / (square * square)
                    total += weight
                    r += weight * red[i]
                    g += weight * green[i]
                    b += weight * blue[i]
                }
                r /= total
                g /= total
                b /= total
                val t = distance / reach
                a = 1 - t * t * (3 - 2 * t)
            }
            light += (0.21f * r + 0.72f * g + 0.07f * b) / 255 * a
            out[row * outWidth + col] =
                ((a * 255).roundToInt() shl 24) or (r.roundToInt() shl 16) or (g.roundToInt() shl 8) or b.roundToInt()
        }
        rows[row] = light / outWidth
    }
    val image = Bitmap.createBitmap(out, outWidth, outHeight, Bitmap.Config.ARGB_8888).asImageBitmap()
    return Halo(image, left, top, cell, rows)
}

/** Points just inside a rounded rectangle, about a cell apart, as x and y in turn. */
private fun outline(
    width: Int,
    height: Int,
    corner: Float,
): FloatArray {
    val points = mutableListOf<Offset>()
    val right = width - 0.5f
    val bottom = height - 0.5f
    var x = corner
    while (x <= width - corner) {
        points += Offset(x, 0.5f)
        points += Offset(x, bottom)
        x += 1f
    }
    var y = corner
    while (y <= height - corner) {
        points += Offset(0.5f, y)
        points += Offset(right, y)
        y += 1f
    }
    val steps = ceil(corner * PI / 2).toInt()
    for (step in 0..steps) {
        val angle = (PI / 2 * step / steps).toFloat()
        val inX = corner - (corner - 0.5f) * cos(angle)
        val inY = corner - (corner - 0.5f) * sin(angle)
        points += Offset(inX, inY)
        points += Offset(width - inX, inY)
        points += Offset(inX, height - inY)
        points += Offset(width - inX, height - inY)
    }
    return FloatArray(points.size * 2) { if (it % 2 == 0) points[it / 2].x else points[it / 2].y }
}
