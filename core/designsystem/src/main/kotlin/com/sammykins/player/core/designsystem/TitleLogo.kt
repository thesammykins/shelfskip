package com.sammykins.player.core.designsystem

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.compose.AsyncImagePainter
import coil3.compose.AsyncImagePreviewHandler
import coil3.compose.LocalAsyncImagePreviewHandler
import coil3.compose.rememberAsyncImagePainter
import coil3.decode.DataSource
import coil3.request.ImageRequest
import coil3.size.Scale
import kotlinx.coroutines.delay
import kotlin.math.sqrt

/** The most a logo may take, and the area every logo in that place gets so wide and tall ones look the same size. */
private class LogoBox(
    val width: Dp,
    val height: Dp,
    val area: Float,
) {
    fun fit(ratio: Float): DpSize {
        val across = sqrt(area * ratio).dp
        val scale = minOf(1f, width / across, height / (across / ratio))
        return DpSize(across * scale, across * scale / ratio)
    }
}

/** Where a logo stands in for a title's name. Each box is at least as wide as the 720 × 224 its URL asks for. */
enum class LogoPlace(
    private val remote: LogoBox,
    private val touch: LogoBox,
) {
    Details(LogoBox(360.dp, 112.dp, 26_000f), LogoBox(300.dp, 92.dp, 18_000f)),

    /** A TV has the least room here, between the buttons at the top and the episode's own name. */
    Episode(LogoBox(360.dp, 76.dp, 15_000f), LogoBox(300.dp, 92.dp, 18_000f)),

    /** Over the short picture beside an episode. */
    Pane(LogoBox(200.dp, 60.dp, 9_000f), LogoBox(200.dp, 60.dp, 9_000f)),
    Player(LogoBox(240.dp, 58.dp, 9_600f), LogoBox(200.dp, 46.dp, 7_200f)),
    ;

    @Composable
    internal fun fit(ratio: Float) = (if (touch()) touch else remote).fit(ratio)

    /** The pixels to ask for. A library saves its logos for [Details], and smaller places use that file. */
    @Composable
    internal fun pixels(): IntSize {
        val box = if (touch()) touch else remote
        return with(LocalDensity.current) { IntSize(box.width.roundToPx(), box.height.roundToPx()) }
    }
}

/** A title's logo while it loads. Remember it before its place shows, so it is ready by then. */
class TitleLogo internal constructor(
    internal val name: String,
    internal val place: LogoPlace,
    internal val painter: AsyncImagePainter?,
    internal val unsure: Boolean,
)

/** The logo at [url] for [name]. [unsure] means the server hasn't said yet whether there is one. */
@Composable
fun rememberTitleLogo(
    name: String,
    url: String?,
    place: LogoPlace,
    unsure: Boolean = false,
): TitleLogo {
    val context = LocalContext.current
    val pixels = place.pixels()
    val painter =
        if (url == null) {
            null
        } else {
            rememberAsyncImagePainter(
                remember(context, url, pixels) {
                    ImageRequest
                        .Builder(context)
                        .data(url)
                        .size(pixels.width, pixels.height)
                        .scale(Scale.FIT)
                        .build()
                },
                filterQuality = FilterQuality.Medium,
            )
        }
    return remember(name, place, painter, unsure) { TitleLogo(name, place, painter, unsure) }
}

/**
 * [logo], or [text] when there is none. The name's space stays empty while the logo loads. Once [text] shows it
 * stays, so a late logo never replaces a name someone is reading. The next visit has the logo saved.
 */
@Composable
fun TitleName(
    logo: TitleLogo,
    modifier: Modifier = Modifier,
    text: @Composable () -> Unit,
) {
    val state = logo.painter?.let { painter -> painter.state.collectAsState().value }
    val loaded = state as? AsyncImagePainter.State.Success
    var late by remember(logo.name) { mutableStateOf(false) }
    val waiting = loaded == null && state !is AsyncImagePainter.State.Error && (logo.painter != null || logo.unsure)
    if (waiting) {
        LaunchedEffect(logo.name) {
            delay(PATIENCE_MS)
            late = true
        }
    }
    val size = loaded?.painter?.intrinsicSize
    val fade by fadeWhenReady(!waiting || late)
    if (loaded != null && size != null && size.width > 0 && size.height > 0 && !late) {
        val saved = loaded.result.dataSource != DataSource.NETWORK
        Image(
            loaded.painter,
            logo.name,
            modifier.size(logo.place.fit(size.width / size.height)).graphicsLayer { alpha = if (saved) 1f else fade },
            contentScale = ContentScale.Fit,
        )
    } else {
        // Still there while it waits, so a screen reader has the name from the start. Not drawn, because even at
        // 1% it leaves a dark shadow of the name on the artwork.
        Box(modifier.graphicsLayer { alpha = fade }.drawWithContent { if (!waiting || late) drawContent() }) { text() }
    }
}

private const val PATIENCE_MS = 1_200L

/** A preview whose logo URLs draw a stand-in: "tall" for two short lines, anything else for one wide one. */
@OptIn(ExperimentalCoilApi::class)
@Composable
fun PreviewLogos(
    profile: DisplayProfile,
    input: Input,
    layout: Layout = Layout.Backdrop,
    content: @Composable () -> Unit,
) = CompositionLocalProvider(
    LocalAsyncImagePreviewHandler provides AsyncImagePreviewHandler { exampleLogo(it.data as? String).asImage() },
) {
    PlayerTheme(profile, layout, input = input, content = content)
}

private fun exampleLogo(name: String?): Bitmap {
    val lines = if (name == "tall") listOf("HARBOUR", "LIGHTS") else listOf("SOUTHERN PASSAGE")
    val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (name == "tall") 0xFFFFC107.toInt() else 0xFFE9E4D8.toInt()
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            textSize = 160f
        }
    val bitmap = createBitmap(lines.maxOf(paint::measureText).toInt(), 140 * lines.size)
    val canvas = Canvas(bitmap)
    lines.forEachIndexed { i, line -> canvas.drawText(line, 0f, 140f * i + 125, paint) }
    return bitmap
}
