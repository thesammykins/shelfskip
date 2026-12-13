@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package com.sammykins.player.core.designsystem

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import com.materialkolor.ktx.samplePixels
import com.materialkolor.quantize.QuantizerCelebi
import com.materialkolor.score.Score
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.random.Random

private const val SEED_SETTLE_MILLIS = 400L
private const val LONG_EDGE = 128
private val LocalField = compositionLocalOf<ImageBitmap?> { null }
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
    var current by remember(mode, projector) { mutableStateOf<Palette?>(null) }
    LaunchedEffect(poster, mode, size, projector, decode) {
        // The first picture colours immediately. Rapid traversal cancels the previous selection.
        if (current != null) delay(SEED_SETTLE_MILLIS)
        current =
            if (poster == null) {
                null
            } else {
                withContext(Dispatchers.Default) {
                    decode(poster)?.let { palette(it, mode, size, projector) }
                }
            }
    }
    PosterTheme(current?.seed) {
        CompositionLocalProvider(LocalField provides current?.image, content = content)
    }
}

private val noise by lazy {
    val random = Random(718)
    val pixels = IntArray(160 * 160) { (255 shl 24) or (random.nextInt(256) * 0x010101) }
    val tile = Bitmap.createBitmap(pixels, 160, 160, Bitmap.Config.ARGB_8888).asImageBitmap()
    ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated))
}

@Composable
internal fun PosterSurface() {
    val image = LocalField.current
    val grain = LocalBackground.current == PosterBackground.Grain
    Box(
        Modifier.fillMaxSize().drawWithContent {
            drawContent()
            if (image != null && grain) drawRect(noise, alpha = 0.162f, blendMode = BlendMode.Overlay)
        },
    ) {
        if (LocalMotion.current) {
            Crossfade(image, animationSpec = PlayerTheme.effects(), label = "Poster") { layer ->
                layer?.let {
                    Image(
                        it,
                        null,
                        Modifier.fillMaxSize(),
                        contentScale = ContentScale.FillBounds,
                        alpha = 0.9f,
                    )
                }
            }
        } else if (image != null) {
            Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds, alpha = 0.9f)
        }
    }
}
