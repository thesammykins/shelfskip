package com.sammykins.player.core.designsystem

import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.materialkolor.ktx.samplePixels
import com.materialkolor.quantize.QuantizerCelebi
import com.materialkolor.score.Score
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The colour Material's colour utilities rank most suitable for a theme in [poster], or null when
 * no colour in it suits one. Reads at most 128 × 128 pixels. Call it off the main thread.
 */
fun posterSeed(poster: ImageBitmap): Color? {
    val pixels = poster.samplePixels().pixels
    val ranked = Score.score(QuantizerCelebi.quantize(pixels, maxColors = 128), desired = 1, fallbackColorArgb = null)
    return ranked.firstOrNull()?.let(::Color)
}

/**
 * [posterSeed] for [poster], worked out in the background. Pass it to [PosterTheme]. A new seed
 * recolours the whole screen, so while focus moves through a row the last seed stays until focus
 * rests on one poster for [SEED_SETTLE_MILLIS]; the first seed applies as soon as it is ready.
 */
@Composable
fun rememberPosterSeed(poster: ImageBitmap?): Color? = rememberSeed(poster) { it }

/** Only the seed survives the worker, not a second copy of the download poster. */
@Composable
fun rememberPosterSeed(poster: ByteArray?): Color? =
    rememberSeed(poster) { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }

@Composable
private fun <T : Any> rememberSeed(
    poster: T?,
    decode: (T) -> ImageBitmap?,
): Color? {
    var seed by remember { mutableStateOf<Color?>(null) }
    var themed by remember { mutableStateOf(false) }
    LaunchedEffect(poster, decode) {
        if (themed) delay(SEED_SETTLE_MILLIS)
        // Resolve the palette on this worker too, before the new seed invalidates the screen.
        seed = poster?.let { withContext(Dispatchers.Default) { decode(it)?.let(::posterSeed)?.also(::schemeFor) } }
        if (poster != null) themed = true
    }
    return seed
}

private const val SEED_SETTLE_MILLIS = 400L
