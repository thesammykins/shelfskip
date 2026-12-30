package com.sammykins.player.core.designsystem

import android.content.Context
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.Extras
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.BlackholeDecoder
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.network.HttpException
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.size.Dimension
import coil3.size.Scale
import coil3.size.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

// All shelves share the limit. Visible cards and page requests never wait for a permit.
private val slots = Semaphore(2)

@Composable
fun PrefetchArtwork(
    grid: LazyGridState,
    artwork: (Int) -> String?,
) {
    // A heading can span the grid. The narrowest item is a card.
    val size = { _: Int -> cardSize(grid.layoutInfo.visibleItemsInfo.minOfOrNull { it.size.width }) }
    PrefetchArtwork(artwork, size) {
        val layout = grid.layoutInfo
        val items = layout.visibleItemsInfo
        if (items.isEmpty()) return@PrefetchArtwork null
        Viewport(items.first().index..items.last().index, layout.maxSpan, grid.direction, layout.totalItemsCount)
    }
}

@Composable
fun PrefetchArtwork(
    row: LazyListState,
    /** The card's shape, when it crops the artwork to a different one. */
    aspectRatio: Float? = null,
    artwork: (Int) -> String?,
) {
    val size = { _: Int -> cardSize(row.layoutInfo.visibleItemsInfo.minOfOrNull { it.size }, aspectRatio) }
    PrefetchArtwork(artwork, size) { row.viewport(1) }
}

/** On a vertical scroll, warm just the first few cards of each approaching row. */
@Composable
fun PrefetchShelves(
    column: LazyListState,
    cardWidth: (shelf: Int) -> Dp,
    cards: Int = 4,
    artwork: (shelf: Int, card: Int) -> String?,
) {
    val density = LocalDensity.current
    val size = { index: Int -> cardSize(with(density) { cardWidth(index / cards).roundToPx() }) }
    PrefetchArtwork({ artwork(it / cards, it % cards) }, size) { column.viewport(cards) }
}

private fun cardSize(
    width: Int?,
    aspectRatio: Float? = null,
): Size {
    if (width == null || width <= 0) return Size.ORIGINAL
    val height = aspectRatio?.let { Dimension((width / it).roundToInt()) } ?: Dimension.Undefined
    return Size(Dimension(width), height)
}

private fun LazyListState.viewport(cards: Int): Viewport? {
    val layout = layoutInfo
    val items = layout.visibleItemsInfo
    if (items.isEmpty()) return null
    val visible = items.first().index * cards until (items.last().index + 1) * cards
    return Viewport(visible, cards, direction, layout.totalItemsCount * cards)
}

private val ScrollableState.direction: Int
    get() =
        when {
            lastScrolledForward -> 1
            lastScrolledBackward -> -1
            else -> 0
        }

private data class Viewport(
    val visible: IntRange,
    val columns: Int,
    val direction: Int,
    val count: Int,
) {
    val edge get() = if (direction > 0) visible.last else visible.first

    fun ahead(lead: Int): IntProgression =
        if (direction > 0) {
            edge + 1..minOf(count - 1, edge + lead)
        } else {
            edge - 1 downTo maxOf(0, edge - lead)
        }
}

@Composable
private fun PrefetchArtwork(
    artwork: (Int) -> String?,
    size: (Int) -> Size,
    viewport: () -> Viewport?,
) {
    if (LocalPlaybackActive.current) return
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val card by rememberUpdatedState(size)
    val home = LocalHomeArtwork.current
    LaunchedEffect(lifecycle, viewport, artwork) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            prefetch(context, artwork, { card(it) }, home, viewport)
        }
    }
}

private fun Duration.smooth(sample: Duration) = if (this == Duration.ZERO) sample else (this + sample) / 2

private suspend fun prefetch(
    context: Context,
    artwork: (Int) -> String?,
    size: (Int) -> Size,
    home: Boolean,
    viewport: () -> Viewport?,
) = coroutineScope {
    val requests = mutableMapOf<Int, Job>()
    var previous: Viewport? = null
    var moved = TimeSource.Monotonic.markNow()
    var cardTime = Duration.ZERO
    var fetchTime = Duration.ZERO
    snapshotFlow(viewport).collect { view ->
        // Compose can clear both direction flags on the final zero-delta scroll.
        if (view?.direction == 0) return@collect
        val last = previous
        previous = view
        if (view == null) {
            requests.values.forEach { it.cancel() }
            requests.clear()
            return@collect
        }
        val now = TimeSource.Monotonic.markNow()
        val elapsed = now - moved
        if (last?.direction != view.direction || last.columns != view.columns || elapsed >= 1.seconds) {
            cardTime = Duration.ZERO
            moved = now
        } else if (view.edge != last.edge) {
            val distance = (view.edge - last.edge) * view.direction
            cardTime = if (distance > 0) cardTime.smooth(elapsed / distance) else Duration.ZERO
            moved = now
        }

        // One spare row beyond the cards likely to pass during a Plex request. Bound even a fling.
        val predicted = if (cardTime == Duration.ZERO) 0.0 else fetchTime / cardTime
        val lead = ceil(view.columns + predicted).toInt().coerceIn(2, 16)
        val ahead = view.ahead(lead)
        requests.entries.removeAll { (index, job) ->
            // Let a running download finish if a visible card is now sharing it.
            val obsolete = index !in ahead && index !in view.visible
            if (obsolete) job.cancel()
            obsolete
        }
        for (index in ahead) {
            requests.getOrPut(index) {
                launch {
                    slots.withPermit {
                        val current = previous ?: return@withPermit
                        if (index in current.visible) return@withPermit
                        val time =
                            withContext(Dispatchers.IO) { artwork(index)?.let { warm(context, it, size(index), home) } }
                        if (time != null) fetchTime = fetchTime.smooth(time)
                    }
                }
            }
        }
    }
}

/** Fill Coil's disk cache without decoding off-screen bitmaps or replacing a cached poster. */
@OptIn(ExperimentalCoilApi::class)
private suspend fun warm(
    context: Context,
    url: String,
    size: Size,
    home: Boolean = false,
): Duration? {
    val cache = SingletonImageLoader.get(context).diskCache ?: return null
    val budget = cache.maxSize
    // Leave a small or shrinking cache to artwork the viewer actually sees.
    if (budget < 16L * 1024 * 1024 || cache.size > budget) return null
    val start = TimeSource.Monotonic.markNow()
    val result = save(context, url, size, home)
    return if (result is SuccessResult && result.dataSource == DataSource.NETWORK) start.elapsedNow() else null
}

@OptIn(ExperimentalCoilApi::class)
private suspend fun save(
    context: Context,
    url: String,
    size: Size,
    home: Boolean,
): ImageResult =
    SingletonImageLoader.get(context).execute(
        ImageRequest
            .Builder(context)
            .data(url)
            .size(size)
            .scale(Scale.FILL)
            .memoryCachePolicy(CachePolicy.READ_ONLY)
            .decoderFactory(BlackholeDecoder.Factory())
            .apply {
                extras[HomeArtwork] = home
                extras[AheadOfTime] = true
            }.build(),
    )

/** Set on requests from Home, which the "Home only" choice still saves. */
val HomeArtwork = Extras.Key(false)

/** Set on requests nobody is looking at yet. They are pointless when the file won't be saved. */
val AheadOfTime = Extras.Key(false)

/** Every poster, logo and backdrop URL in a library. */
class LibraryArtwork(
    val posters: List<String>,
    val logos: List<String>,
    val backdrops: List<String>,
)

/** One viewer's library on one server. Every call but [unmetered] can read from the server or disk. */
interface ArtworkLibrary {
    val unmetered: Boolean

    /** [sizes] names the pixels this screen needs. Another screen's files don't count as saved. */
    suspend fun due(sizes: String): Boolean

    fun list(): LibraryArtwork

    fun saved(sizes: String)
}

/**
 * Save a library's artwork while the app is open and nothing plays. Leaving the app pauses it, and coming back
 * carries on from there.
 */
@OptIn(ExperimentalCoilApi::class)
@Composable
fun SaveLibraryArtwork(library: ArtworkLibrary) {
    if (LocalPlaybackActive.current) return
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val poster = with(LocalDensity.current) { posterWidth.roundToPx() }
    val logo = LogoPlace.Details.pixels()
    val hero = heroPixels()
    LaunchedEffect(library, lifecycle, poster, logo, hero) {
        val sizes = arrayOf(cardSize(poster), Size(logo.width, logo.height), Size(hero.width, hero.height))
        val pass =
            LibraryPass(library, sizes[0], sizes[1], sizes[2]) { url, size ->
                val result = save(context, url, size, false)
                // A picture the server says it doesn't have isn't a sign that the server has gone.
                result is SuccessResult || ((result as ErrorResult).throwable as? HttpException)?.response?.code == 404
            }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (pass.finished) return@repeatOnLifecycle
            // Home's own artwork comes first.
            delay(20.seconds)
            withContext(Dispatchers.IO) { SingletonImageLoader.get(context).diskCache?.let { pass.run(it) } }
        }
    }
}

/**
 * One look through a library, two files at a time. A saved file is only looked up, so a later pass fetches just
 * what is new or changed. It stops short of filling the cache, because going on would push out what it had just
 * saved.
 */
@OptIn(ExperimentalCoilApi::class)
internal class LibraryPass(
    private val library: ArtworkLibrary,
    private val poster: Size,
    private val logo: Size,
    private val hero: Size,
    private val save: suspend (url: String, size: Size) -> Boolean,
) {
    private val sizes = "${poster.width}-${logo.width}x${logo.height}-${hero.width}x${hero.height}"
    private var files: List<Pair<String, Size>>? = null
    private val next = AtomicInteger()
    private val failures = AtomicInteger()
    var finished = false
        private set

    suspend fun run(cache: DiskCache) {
        if (!library.due(sizes)) {
            finished = true
            return
        }
        // With no room to save anything, look again when the viewer comes back.
        if (cache.maxSize == 0L) return
        val all =
            files ?: try {
                val artwork = library.list()
                // Backdrops are the largest by far, so a cache that fills up has everything else.
                artwork.posters.distinct().map { it to poster } + artwork.logos.distinct().map { it to logo } +
                    artwork.backdrops.distinct().map { it to hero }
            } catch (_: IOException) {
                return // Try again when the viewer comes back.
            } catch (_: IllegalArgumentException) {
                return // One malformed title must not close the app.
            }
        files = all
        // Leaving the app can cancel the last two part-way, and a server that dropped out sent none of the last few.
        next.set(maxOf(0, next.get() - 2 - failures.getAndSet(0)))
        coroutineScope {
            repeat(2) {
                launch {
                    while (failures.get() < 5 && cache.size < cache.maxSize / 10 * 9) {
                        if (!library.unmetered) {
                            delay(60.seconds)
                            continue
                        }
                        val (url, size) = all.getOrNull(next.getAndIncrement()) ?: break
                        if (save(url, size)) failures.set(0) else failures.incrementAndGet()
                    }
                }
            }
        }
        if (failures.get() < 5 && cache.maxSize > 0L) {
            finished = true
            library.saved(sizes)
        }
    }
}
