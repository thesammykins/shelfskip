package com.sammykins.player.core.designsystem

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.BitmapImage
import coil3.SingletonImageLoader
import coil3.request.SuccessResult
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.random.Random

/** Pictures the cards on screen are still waiting for. A failed one counts as finished. */
@Stable
internal class PendingArtwork {
    private val loading = mutableStateMapOf<Any, Unit>()
    val none get() = loading.isEmpty()

    fun start(card: Any) {
        loading[card] = Unit
    }

    fun finish(card: Any) {
        loading.remove(card)
    }
}

/** Call before the image, so a picture already in memory can't finish before it starts. */
@Composable
internal fun rememberPending(url: String?): () -> Unit {
    val pending = LocalPendingArtwork.current ?: return {}
    val card = remember(url) { Any() }
    DisposableEffect(pending, card) {
        if (url != null) pending.start(card)
        onDispose { pending.finish(card) }
    }
    return remember(pending, card) { { pending.finish(card) } }
}

/** The first connection to a server: its posters fill the screen as they are saved for Home. */
@Stable
internal class SetupWall {
    class Tile(
        val url: String,
    ) {
        var image by mutableStateOf<ImageBitmap?>(null)
        var settled by mutableStateOf(false)
    }

    val tiles = mutableStateListOf<Tile>()
    val cards = PendingArtwork()

    /** False once Home is ready, time is up or the viewer skips. */
    var waiting by mutableStateOf(true)

    /** Whether every shelf has been listed, so the total is known. */
    var listed by mutableStateOf(false)
        private set

    /** Turning the device can leave fewer places than posters. One without a place is never drawn, so nothing waits. */
    private var room by mutableIntStateOf(0)
    private val placed get() = tiles.take(room)

    val ready get() = listed && cards.none && placed.all { it.settled }
    val progress get() = if (listed && tiles.isNotEmpty()) placed.count { it.settled } / placed.size.toFloat() else 1f

    /** Later shelves can arrive after Continue Watching. Posters already placed never move. */
    fun offer(
        shelves: List<List<String>>,
        complete: Boolean,
        room: Int,
    ) {
        this.room = room
        val first = shelves.flatMap { it.take(6) }
        for (url in if (complete) first + shelves.flatten() else first) {
            if (tiles.size >= room) break
            if (tiles.none { it.url == url }) tiles += Tile(url)
        }
        listed = complete
    }
}

@Composable
internal fun SetupPosters(
    wall: SetupWall,
    shelves: List<List<String>>,
    complete: Boolean,
    cacheOnly: Boolean,
    modifier: Modifier = Modifier,
) {
    val tile = if (touch()) 130.dp else 148.dp
    val gap = if (touch()) 10.dp else 12.dp
    val glasses = LocalDisplayProfile.current == DisplayProfile.Glasses
    val ground = if (glasses) Color.Black else MaterialTheme.colorScheme.background
    BoxWithConstraints(
        modifier.fillMaxSize().drawWithContent {
            drawContent()
            // Keep the name readable over any poster.
            drawRect(
                Brush.radialGradient(
                    0f to ground.copy(alpha = 0.94f),
                    0.45f to ground.copy(alpha = 0.86f),
                    1f to ground.copy(alpha = 0f),
                    center = center,
                    radius = minOf(330.dp.toPx(), size.width * 0.63f),
                ),
            )
        },
    ) {
        val columns = ((maxWidth + gap) / (tile + gap)).roundToInt().coerceAtLeast(1)
        val rows = ceil((maxHeight + gap) / (tile * 1.5f + gap)).toInt().coerceAtLeast(1)
        val cells =
            remember(columns, rows) {
                // Scatter the posters, and fill the ones behind the name last.
                List(columns * rows) { it % columns to it / columns }.shuffled(Random(4)).sortedBy { (x, y) ->
                    hypot((x - (columns - 1) / 2f), (y - (rows - 1) / 2f)) < 1f
                }
            }
        LaunchedEffect(shelves, complete, cells) { wall.offer(shelves, complete, minOf(cells.size, 30)) }
        val left = (maxWidth - (tile + gap) * columns + gap) / 2
        val top = (maxHeight - (tile * 1.5f + gap) * rows + gap) / 2
        for ((index, poster) in wall.tiles.withIndex()) {
            val (x, y) = cells.getOrNull(index) ?: break
            key(poster.url) {
                SetupPoster(
                    poster,
                    cacheOnly,
                    Modifier
                        .offset(left + (tile + gap) * x, top + (tile * 1.5f + gap) * y)
                        .size(tile, tile * 1.5f),
                )
            }
        }
    }
}

@Composable
private fun SetupPoster(
    tile: SetupWall.Tile,
    cacheOnly: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // Ask for the size a card on Home draws, so both use one file and one bitmap.
    val width = with(LocalDensity.current) { posterWidth.roundToPx() }
    val request = rememberThumbnailRequest(tile.url, cacheOnly, IntSize(width, width * 3 / 2))
    LaunchedEffect(tile, request) {
        if (tile.settled) return@LaunchedEffect
        val result = SingletonImageLoader.get(context).execute(request)
        val bitmap: Bitmap? = ((result as? SuccessResult)?.image as? BitmapImage)?.bitmap
        tile.image = bitmap?.asImageBitmap()
        // A saved Home shows before its server connects. Ask again then for a poster that isn't saved.
        tile.settled = bitmap != null || !cacheOnly
    }
    val shown by animateFloatAsState(
        if (tile.image == null) 0f else 1f,
        if (LocalMotion.current) tween(420) else snap(),
        label = "Setup poster",
    )
    val image = tile.image ?: return
    Image(
        image,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier =
            modifier
                .graphicsLayer {
                    alpha = 0.75f * shown
                    scaleX = 0.9f + 0.1f * shown
                    scaleY = scaleX
                }.clip(RoundedCornerShape(12.dp)),
    )
}

/** Drawn as if focused: on a remote, OK always means Skip here. */
@Composable
internal fun SkipSetup(
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier
            .clip(CircleShape)
            .background(colors.inverseSurface)
            .pointerInput(onSkip) { detectTapGestures { onSkip() } }
            .padding(horizontal = 28.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        PlayerText("Skip", style = PlayerTheme.type.label, color = colors.inverseOnSurface)
    }
}
