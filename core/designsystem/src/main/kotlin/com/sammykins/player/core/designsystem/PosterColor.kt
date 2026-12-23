@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package com.sammykins.player.core.designsystem

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Matrix
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.util.LruCache
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositeShader
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toIntSize
import com.materialkolor.ktx.samplePixels
import com.materialkolor.quantize.QuantizerCelebi
import com.materialkolor.score.Score
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val TOUCH_SETTLE_MILLIS = 64L
private const val REMOTE_SETTLE_MILLIS = 140L
private const val REMOTE_REPEAT_MILLIS = 600L
private const val MISSING_POSTER_GRACE_MILLIS = 400L
private const val LONG_EDGE = 128
private const val FIELD_OPACITY = 0.9f
private const val GRAIN_OPACITY = 0.162f
private val LocalField = compositionLocalOf<ImageBitmap?> { null }
internal val LocalStillPoster = compositionLocalOf<StillPoster?> { null }
private val fields =
    object : LruCache<IntSize, PosterField>(2) {
        override fun create(key: IntSize) = PosterField(key.width, key.height)
    }

/** Use the decoded thumbnail, including offline artwork. Never fetch a backdrop just for colour. */
@Composable
fun CatalogTheme(
    poster: ImageBitmap?,
    content: @Composable () -> Unit,
) = CatalogTheme(poster, { it }, content)

@Composable
fun CatalogTheme(
    poster: ByteArray?,
    content: @Composable () -> Unit,
) = CatalogTheme(poster, { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }, content)

internal class Palette(
    val seed: Color?,
    val image: ImageBitmap?,
)

private data class PaletteKey(
    val poster: Any,
    val mode: PosterBackground?,
    val size: IntSize,
    val projector: Boolean,
)

// Opening a title reuses the palette its card already chose, so the page starts in the same colours.
private val palettes = LruCache<PaletteKey, Palette>(4)

private fun paletteKey(
    poster: Any,
    mode: PosterBackground?,
    size: IntSize,
    projector: Boolean,
) = PaletteKey((poster as? ImageBitmap)?.asAndroidBitmap() ?: poster, mode, size, projector)

internal fun palette(
    poster: ImageBitmap,
    mode: PosterBackground?,
    size: IntSize,
    projector: Boolean,
): Palette {
    val sample = poster.samplePixels()
    val ranked =
        Score.score(
            QuantizerCelebi.quantize(sample.pixels, maxColors = 128),
            desired = if (mode == PosterBackground.Grain) 5 else 1,
            fallbackColorArgb = null,
        )
    val seed = ranked.firstOrNull()?.let(::Color)?.also(::schemeFor)
    val image =
        mode?.let {
            fields.get(size)?.render(it, sample, ranked, projector)?.let { pixels ->
                Bitmap.createBitmap(pixels, size.width, size.height, Bitmap.Config.ARGB_8888).asImageBitmap()
            }
        }
    return Palette(seed, image)
}

@Composable
private fun <T : Any> CatalogTheme(
    poster: T?,
    decode: (T) -> ImageBitmap?,
    content: @Composable () -> Unit,
) {
    val mode = LocalBackground.current
    val projector = LocalDisplayProfile.current == DisplayProfile.Projector
    val window = LocalWindowInfo.current.containerSize
    val scale = LONG_EDGE.toFloat() / maxOf(window.width, window.height, 1)
    val size =
        IntSize(
            (window.width * scale).roundToInt().coerceAtLeast(1),
            (window.height * scale).roundToInt().coerceAtLeast(1),
        )
    val touch = touch()
    var lastMove by remember(touch) { mutableStateOf<TimeMark?>(null) }
    var current by remember(mode, projector) {
        mutableStateOf(poster?.let { palettes[paletteKey(it, mode, size, projector)] })
    }
    LaunchedEffect(poster, mode, size, projector, decode, touch) {
        if (current != null) {
            when {
                // A selection can arrive before its thumbnail. Don't flash the default theme in between.
                poster == null -> {
                    delay(MISSING_POSTER_GRACE_MILLIS)
                }

                touch -> {
                    delay(TOUCH_SETTLE_MILLIS)
                }

                else -> {
                    // Respond to a single press quickly, but skip intermediate palettes while scrolling.
                    val elapsed = lastMove?.elapsedNow()?.inWholeMilliseconds
                    lastMove = TimeSource.Monotonic.markNow()
                    delay(
                        if (elapsed != null &&
                            elapsed < REMOTE_REPEAT_MILLIS
                        ) {
                            REMOTE_REPEAT_MILLIS
                        } else {
                            REMOTE_SETTLE_MILLIS
                        },
                    )
                }
            }
        }
        current =
            if (poster == null) {
                null
            } else {
                val key = paletteKey(poster, mode, size, projector)
                palettes[key] ?: withContext(Dispatchers.Default) {
                    decode(poster)?.let { palette(it, mode, size, projector) }
                }?.also { palettes.put(key, it) }
            }
    }
    PosterTheme(current?.seed) {
        CompositionLocalProvider(LocalField provides current?.image, content = content)
    }
}

/** A blurred crop of a poster in the [shape] of a wide space, to fill it until its own picture arrives. */
internal fun ImageBitmap.softened(shape: IntSize): ImageBitmap {
    val height = (STAND_IN_WIDTH * shape.height / shape.width.coerceAtLeast(1)).coerceIn(8, STAND_IN_WIDTH)
    val pixels = PosterField(STAND_IN_WIDTH, height).softenedCrop(samplePixels())
    return Bitmap.createBitmap(pixels, STAND_IN_WIDTH, height, Bitmap.Config.ARGB_8888).asImageBitmap()
}

// Blurred this much, a wider copy would look the same.
private const val STAND_IN_WIDTH = 96

private val noise by lazy {
    val random = Random(718)
    val pixels = IntArray(160 * 160) { (255 shl 24) or (random.nextInt(256) * 0x010101) }
    val tile = Bitmap.createBitmap(pixels, 160, 160, Bitmap.Config.ARGB_8888).asImageBitmap()
    ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated))
}

@Composable
internal fun rememberStillPoster(base: Color): StillPoster? {
    // A nested bitmap shader can't request smooth scaling before Android 13. Use the Image path there.
    if (Build.VERSION.SDK_INT < 33 || LocalMotion.current || touch()) return null
    val image = LocalField.current
    val grain = LocalBackground.current == PosterBackground.Grain
    return remember(base, image, grain) {
        StillPoster { size ->
            fun solid(color: Color) = LinearGradientShader(Offset.Zero, Offset(1f, 0f), listOf(color, color))
            if (image == null || size.isEmpty()) return@StillPoster solid(base)
            val field = BitmapShader(image.asAndroidBitmap(), Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            field.filterMode = BitmapShader.FILTER_MODE_LINEAR
            field.setLocalMatrix(Matrix().apply { setScale(size.width / image.width, size.height / image.height) })
            val tint = base.copy(alpha = 1f - FIELD_OPACITY)
            if (!grain) return@StillPoster CompositeShader(field, solid(tint), BlendMode.SrcOver)
            RuntimeShader(GRAIN_SHADER).apply {
                setInputShader("field", field)
                setInputShader("tile", noise.createShader(size))
                setColorUniform("tint", tint.toArgb())
                setFloatUniform(
                    "opacity",
                    Color.Black
                        .copy(alpha = GRAIN_OPACITY)
                        .toArgb()
                        .ushr(24) / 255f,
                )
            }
        }
    }
}

// Overlay adds signed grain in proportion to each channel's distance from black or white.
private const val GRAIN_SHADER = """
    uniform shader field;
    uniform shader tile;
    layout(color) uniform half4 tint;
    uniform float opacity;
    half4 main(float2 p) {
        half3 c = mix(field.eval(p).rgb, tint.rgb, tint.a);
        half grain = (2.0 * tile.eval(p).r - 1.0) * opacity;
        return half4(c + grain * min(c, 1.0 - c), 1.0);
    }
"""

/** TV shelves can sample a stationary background without copying it into a screen-sized texture. */
internal class StillPoster(
    shaderFor: (Size) -> Shader,
) {
    var bounds by mutableStateOf(Rect.Zero)
    val shader by derivedStateOf { shaderFor(bounds.size) }
}

internal fun DrawScope.drawGrain() = drawRect(noise, alpha = GRAIN_OPACITY, blendMode = BlendMode.Overlay)

private class PosterFade(
    image: ImageBitmap?,
) {
    private var from by mutableStateOf<ImageBitmap?>(null)
    private var to by mutableStateOf(image)
    private var fraction by mutableFloatStateOf(1f)
    private var fromAlpha = FIELD_OPACITY
    private val paint = Paint()

    suspend fun fadeTo(
        image: ImageBitmap?,
        effects: FiniteAnimationSpec<Float>,
    ) {
        if (image === to) return
        // Flatten an interrupted fade at thumbnail resolution. Never stack full-screen layers.
        val field = to ?: from
        if (fraction == 1f || field == null) {
            from = to
            fromAlpha = FIELD_OPACITY
        } else {
            from =
                ImageBitmap(field.width, field.height).also {
                    draw(Canvas(it), IntSize(it.width, it.height))
                }
            fromAlpha = 1f // The snapshot already includes the surface opacity.
        }
        to = image
        fraction = 0f
        val system = coroutineContext[MotionDurationScale]
        val slow =
            object : MotionDurationScale {
                override val scaleFactor get() = 4f * (system?.scaleFactor ?: 1f)
            }
        withContext(slow) { animate(0f, 1f, animationSpec = effects) { value, _ -> fraction = value } }
        from = null
    }

    fun draw(
        canvas: Canvas,
        size: IntSize,
    ) {
        from?.let {
            paint.alpha = fromAlpha * (1f - fraction)
            canvas.drawImageRect(it, dstSize = size, paint = paint)
        }
        to?.let {
            paint.alpha = FIELD_OPACITY * fraction
            canvas.drawImageRect(it, dstSize = size, paint = paint)
        }
    }
}

@Composable
internal fun PosterSurface() {
    val image = LocalField.current
    val grain = LocalBackground.current == PosterBackground.Grain
    val motion = LocalMotion.current
    val fade = remember(motion, if (motion) null else image) { PosterFade(image) }
    if (motion) {
        val effects = PlayerTheme.effects<Float>()
        LaunchedEffect(image) { fade.fadeTo(image, effects) }
    }
    Canvas(Modifier.fillMaxSize()) {
        drawIntoCanvas { fade.draw(it, size.toIntSize()) }
        if (image != null && grain) drawGrain()
    }
}
