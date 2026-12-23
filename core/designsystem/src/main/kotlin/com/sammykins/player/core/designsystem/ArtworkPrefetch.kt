package com.sammykins.player.core.designsystem

import android.content.Context
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.BlackholeDecoder
import coil3.decode.DataSource
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.math.ceil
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
    PrefetchArtwork(artwork) {
        val layout = grid.layoutInfo
        val items = layout.visibleItemsInfo
        if (items.isEmpty()) return@PrefetchArtwork null
        Viewport(items.first().index..items.last().index, layout.maxSpan, grid.direction, layout.totalItemsCount)
    }
}

@Composable
fun PrefetchArtwork(
    row: LazyListState,
    artwork: (Int) -> String?,
) {
    PrefetchArtwork(artwork) { row.viewport(1) }
}

/** On a vertical scroll, warm just the first few cards of each approaching row. */
@Composable
fun PrefetchShelves(
    column: LazyListState,
    cards: Int = 4,
    artwork: (shelf: Int, card: Int) -> String?,
) {
    PrefetchArtwork({ artwork(it / cards, it % cards) }) { column.viewport(cards) }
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
    viewport: () -> Viewport?,
) {
    if (LocalPlaybackActive.current) return
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, viewport, artwork) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { prefetch(context, artwork, viewport) }
    }
}

private fun Duration.smooth(sample: Duration) = if (this == Duration.ZERO) sample else (this + sample) / 2

private suspend fun prefetch(
    context: Context,
    artwork: (Int) -> String?,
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
                        val time = withContext(Dispatchers.IO) { artwork(index)?.let { warm(context, it) } }
                        if (time != null) fetchTime = fetchTime.smooth(time)
                    }
                }
            }
        }
    }
}

/**
 * Start fetching artwork a screen is about to show, such as a title's backdrop while its details load.
 * Leaving the screen cancels the download.
 */
@Composable
fun WarmArtwork(url: String?) {
    if (url == null) return
    val context = LocalContext.current
    LaunchedEffect(url) { withContext(Dispatchers.IO) { warm(context, url) } }
}

/** Fill Coil's disk cache without decoding off-screen bitmaps or replacing a cached poster. */
@OptIn(ExperimentalCoilApi::class)
private suspend fun warm(
    context: Context,
    url: String,
): Duration? {
    val loader = SingletonImageLoader.get(context)
    val cache = loader.diskCache ?: return null
    val budget = cache.maxSize
    // Leave a small or shrinking cache to artwork the viewer actually sees.
    if (budget < 16L * 1024 * 1024 || cache.size > budget) return null
    val request =
        ImageRequest
            .Builder(context)
            .data(url)
            .memoryCachePolicy(CachePolicy.READ_ONLY)
            .decoderFactory(BlackholeDecoder.Factory())
            .build()
    val start = TimeSource.Monotonic.markNow()
    val result = loader.execute(request)
    return if (result is SuccessResult && result.dataSource == DataSource.NETWORK) start.elapsedNow() else null
}
