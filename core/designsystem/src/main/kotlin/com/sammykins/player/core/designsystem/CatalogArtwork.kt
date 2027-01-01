package com.sammykins.player.core.designsystem

import android.graphics.Bitmap
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toOffset
import coil3.BitmapImage
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.rememberAsyncImagePainter
import coil3.decode.DataSource
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.size.Precision
import kotlin.math.roundToInt

@Composable
internal fun rememberThumbnailRequest(
    url: String,
    cacheOnly: Boolean,
    size: IntSize? = null,
    fadeIn: Boolean = false,
): ImageRequest {
    val context = LocalContext.current
    // Keep successful requests intact when Plex connects. Only cache misses need a network retry.
    var cacheHit by remember(context, url, size) { mutableStateOf(false) }
    val offline = cacheOnly || cacheHit
    val home = LocalHomeArtwork.current
    val fade = fadeIn && LocalMotion.current
    return remember(context, url, offline, size, home, fade) {
        ImageRequest
            .Builder(context)
            .data(url)
            .allowHardware(false) // The theme reads the poster pixels.
            .apply {
                extras[HomeArtwork] = home
                if (offline) {
                    networkCachePolicy(CachePolicy.DISABLED)
                    listener(onSuccess = { _, _ -> cacheHit = true }, onError = { _, _ -> cacheHit = false })
                }
                if (size != null) size(size.width, size.height)
                // Coil leaves already-decoded memory hits alone. The image still fills the same card.
                if (fade) crossfade(280)
            }.build()
    }
}

/**
 * The poster at [url] for colour only. A card showing the same URL has usually decoded it already,
 * so this returns that bitmap instead of downloading the poster again.
 */
@Composable
fun rememberPosterImage(url: String?): ImageBitmap? {
    val context = LocalContext.current
    val loader = SingletonImageLoader.get(context)
    var image by remember(url) {
        // Each width a card has drawn is its own entry under the same URL.
        val cached =
            loader.memoryCache?.let { cache ->
                cache.keys
                    .filter { it.key == url }
                    .mapNotNull { (cache[it]?.image as? BitmapImage)?.bitmap }
                    .firstOrNull { it.config != Bitmap.Config.HARDWARE }
            }
        mutableStateOf(cached?.asImageBitmap())
    }
    LaunchedEffect(url) {
        if (url == null || image != null) return@LaunchedEffect
        val request =
            ImageRequest
                .Builder(context)
                .data(url)
                .allowHardware(false) // Cards decode software bitmaps, and the theme reads the pixels.
                .size(96, 144)
                .precision(Precision.INEXACT) // Take a card's larger bitmap from memory.
                .build()
        val result = loader.execute(request)
        image = ((result as? SuccessResult)?.image as? BitmapImage)?.bitmap?.asImageBitmap()
    }
    return image
}

/** The still behind a [DetailHero]. It fades in over [standIn], the title's poster, unless it's already in memory. */
@Composable
fun HeroArtwork(
    url: String?,
    standIn: ImageBitmap?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val hero = heroPixels()
    val edges = LocalHeroEdges.current
    var loaded by remember(url) { mutableStateOf(false) }
    var atOnce by remember(url) { mutableStateOf(false) }
    val fade by key(url) { fadeWhenReady(loaded) }
    val covered by remember(url) { derivedStateOf { atOnce || fade == 1f } }
    if (url != null && edges != null && loaded) {
        // The full picture may be a hardware bitmap, whose pixels can't be read. This decodes its saved file small.
        LaunchedEffect(url, edges) {
            val request =
                ImageRequest
                    .Builder(context)
                    .data(url)
                    .allowHardware(false)
                    .size(320, 180)
                    .build()
            val result = SingletonImageLoader.get(context).execute(request)
            edges.picture = ((result as? SuccessResult)?.image as? BitmapImage)?.bitmap?.asImageBitmap()
        }
        DisposableEffect(url, edges) { onDispose { edges.picture = null } }
    }
    Box(modifier.fillMaxSize()) {
        if (standIn != null && !covered) {
            val soft = remember(standIn, hero) { standIn.softened(hero) }
            Image(
                soft,
                null,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.High,
            )
        }
        if (url != null) {
            AsyncImage(
                remember(context, url, hero) {
                    ImageRequest
                        .Builder(context)
                        .data(url)
                        .size(hero.width, hero.height)
                        .build()
                },
                contentDescription = null,
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = if (atOnce) 1f else fade },
                contentScale = ContentScale.Crop,
                onSuccess = {
                    atOnce = it.result.dataSource == DataSource.MEMORY_CACHE
                    loaded = true
                },
            )
        }
    }
}

@Composable
private fun thumbnailTint(): ColorFilter? {
    val brightness = LocalDisplayProfile.current.backdropBrightness
    if (brightness >= 1f) return null
    return ColorFilter.tint(Color.Black.copy(alpha = 1f - brightness), BlendMode.SrcAtop)
}

@Composable
fun CatalogThumbnail(
    url: String?,
    onImage: (ImageBitmap) -> Unit,
    modifier: Modifier = Modifier,
    cacheOnly: Boolean = false,
) {
    if (url == null) return
    val done = rememberPending(url)
    AsyncImage(
        rememberThumbnailRequest(url, cacheOnly, fadeIn = true),
        contentDescription = null,
        modifier = modifier.fillMaxSize(),
        contentScale = ContentScale.Crop,
        colorFilter = thumbnailTint(),
        onSuccess = {
            (it.result.image as? BitmapImage)?.bitmap?.asImageBitmap()?.let(onImage)
            done()
        },
        onError = { done() },
    )
}

/** One visible title can move between a preview and a larger crop without restarting Coil. */
class CatalogStill internal constructor(
    internal val painter: Painter?,
    bitmap: State<ImageBitmap?>,
) {
    val image by bitmap
}

@Composable
fun rememberCatalogStill(
    url: String?,
    size: IntSize,
    cacheOnly: Boolean,
): CatalogStill {
    val bitmap = remember(url, size) { mutableStateOf<ImageBitmap?>(null) }
    val done = rememberPending(url)
    val painter =
        if (url == null) {
            null
        } else {
            rememberAsyncImagePainter(
                rememberThumbnailRequest(url, cacheOnly, size, fadeIn = true),
                contentScale = ContentScale.Crop,
                onSuccess = {
                    bitmap.value = (it.result.image as? BitmapImage)?.bitmap?.asImageBitmap()
                    done()
                },
                onError = { done() },
            )
        }
    return remember(painter, bitmap) { CatalogStill(painter, bitmap) }
}

@Composable
fun CatalogThumbnail(
    still: CatalogStill,
    modifier: Modifier = Modifier,
) {
    Image(
        still.painter ?: return,
        contentDescription = null,
        modifier = modifier.fillMaxSize(),
        contentScale = ContentScale.Crop,
        colorFilter = thumbnailTint(),
    )
}

@Composable
fun EpisodesLeft(
    count: Int?,
    modifier: Modifier = Modifier,
) {
    if (count == null || count <= 0) return
    PlayerText(
        count.toString(),
        modifier
            .background(Color.Black.copy(alpha = 0.82f), CircleShape)
            .padding(horizontal = 9.dp, vertical = 3.dp)
            .clearAndSetSemantics {
                contentDescription = if (count == 1) "1 episode left" else "$count episodes left"
            },
        style = PlayerTheme.type.readout,
        color = Color.White,
        maxLines = 1,
    )
}

/** Marks a finished title on its picture. */
@Composable
fun WatchedTick(modifier: Modifier = Modifier) {
    Box(modifier.background(Color.Black.copy(alpha = 0.82f), CircleShape).padding(3.dp)) {
        Icon(PlayerIcons.Watched, "Watched", Modifier.size(16.dp), tint = Color.White)
    }
}

@Composable
fun PosterProgress(
    fraction: Float?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    if (fraction == null) return
    val inset = if (compact) 4.dp else 8.dp
    Box(
        modifier
            .padding(horizontal = inset, vertical = inset)
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.76f), CircleShape),
    ) {
        Spacer(
            Modifier
                .fillMaxWidth(fraction)
                .height(if (compact) 4.dp else 6.dp)
                .background(PlayerTheme.colors.primary, CircleShape),
        )
    }
}

@Composable
fun CatalogPoster(
    title: String,
    subtitle: String?,
    url: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusModifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onImage: (ImageBitmap) -> Unit = {},
    asRow: Boolean = false,
    /** The poster's width in a row. */
    rowPoster: Dp = 75.dp,
    /** For a title that can't be opened. */
    dimmed: Boolean = false,
    unwatchedEpisodes: Int? = null,
    progress: Float? = null,
    watched: Boolean = false,
) {
    val picture = if (dimmed) Modifier.alpha(0.35f) else Modifier
    val label = listOfNotNull(title, subtitle, "Watched".takeIf { watched }).joinToString()
    val target =
        focusModifier.fillMaxWidth().semantics {
            contentDescription =
                if (progress == null) label else "$label, ${(progress * 100).roundToInt().coerceIn(1, 99)}% watched"
        }
    if (asRow) {
        val shape = RoundedCornerShape(10.dp)
        val colors = MaterialTheme.colorScheme
        ClickSurface(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = modifier.then(target),
            cue = Cue.Open,
            shape = clickShape(shape),
            colors = clickColors(Color.Transparent, colors.onSurface),
            scale = clickScale(FocusScale.ROW),
            glow = clickGlow(focusGlow()),
        ) {
            Bridged {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .width(rowPoster)
                            .aspectRatio(2f / 3f)
                            .clip(shape)
                            .then(picture)
                            .background(colors.primaryContainer),
                    ) {
                        CatalogThumbnail(url, onImage)
                        PosterProgress(progress, Modifier.align(Alignment.BottomCenter), compact = true)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val visual = Modifier.clearAndSetSemantics {}
                        PlayerText(title, visual, style = PlayerTheme.type.label)
                        if (subtitle != null) PlayerText(subtitle, visual, style = PlayerTheme.type.caption)
                    }
                    val corner = Modifier.align(Alignment.Top).padding(top = 4.dp, end = 6.dp)
                    EpisodesLeft(unwatchedEpisodes, corner)
                    // The row's own label says it.
                    if (watched) WatchedTick(corner.clearAndSetSemantics {})
                }
            }
        }
        return
    }
    Column(modifier) {
        MediaCard(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = target,
        ) {
            Box(
                picture.fillMaxSize().background(PlayerTheme.colors.primaryContainer),
                contentAlignment = Alignment.BottomStart,
            ) {
                PlayerText(
                    title,
                    Modifier.padding(12.dp).clearAndSetSemantics {},
                    style = PlayerTheme.type.title,
                    color = PlayerTheme.colors.onPrimaryContainer,
                    maxLines = 3,
                )
                CatalogThumbnail(url, onImage)
                EpisodesLeft(unwatchedEpisodes, Modifier.align(Alignment.TopEnd).padding(8.dp))
                if (watched) WatchedTick(Modifier.align(Alignment.TopEnd).padding(8.dp).clearAndSetSemantics {})
                PosterProgress(progress, Modifier.align(Alignment.BottomCenter))
            }
        }
        PlayerText(
            title,
            Modifier.padding(top = 8.dp).clearAndSetSemantics {},
            style = PlayerTheme.type.label.copy(hyphens = Hyphens.Auto),
            maxLines = 2,
        )
        if (subtitle != null) {
            PlayerText(
                subtitle,
                Modifier.clearAndSetSemantics {},
                style = PlayerTheme.type.caption,
                color = PlayerTheme.colors.onSurfaceVariant,
                maxLines = if (touch()) 2 else 1,
            )
        }
    }
}

/** Give up a column before a long word breaks at the last letter. */
val posterWidth
    @Composable get() = (if (touch()) 112.dp else 120.dp) * LocalDensity.current.fontScale.coerceIn(1f, 1.8f)

/** The poster's width in a [CatalogGrid] shown as a list. */
val listPoster = 44.dp

/**
 * Use the grid's measured space, including its insets, so a single poster never buries its own title. A [list] has
 * room for a long name beside each small poster.
 */
@Composable
fun CatalogGrid(
    state: LazyGridState,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = focusRoom,
    list: Boolean = false,
    content: LazyGridScope.(asRows: Boolean) -> Unit,
) {
    val gap = 16.dp
    val minimum = posterWidth
    BoxWithConstraints(modifier) {
        val narrow =
            with(LocalDensity.current) {
                constraints.maxWidth < 2 * minimum.roundToPx() + gap.roundToPx()
            }
        val rows = list || (touch() && narrow)
        LazyVerticalGrid(
            columns = GridCells.Adaptive(if (list) ListColumn else minimum),
            state = state,
            // The lift needs room, but the posters still start where the headings do.
            modifier = Modifier.bleed(horizontalPadding).frostedEdges(state, vertical = true),
            contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(if (list) 8.dp else 20.dp),
        ) { content(rows) }
    }
}

private val ListColumn = 340.dp

private const val SLIDE = 350

/** Titles on their way from where they were on screen to where the grid has already laid them out. */
class GridSlide internal constructor(
    private val grid: LazyGridState,
    /** How many titles the grid holds. Anything after them is its footer. */
    internal val size: Int,
    private val from: Map<Any, Offset>,
    private val focused: Any?,
) {
    internal var progress by mutableFloatStateOf(if (from.isEmpty()) 1f else 0f)
    private val moving by derivedStateOf { progress < 1f }

    /** How far an item is drawn from its place, or null for one that wasn't on screen. */
    internal fun away(item: LazyGridItemInfo): Offset? =
        if (progress == 1f) Offset.Zero else from[item.key]?.let { (it - item.offset.toOffset()) * (1f - progress) }

    internal fun place(key: Any) = grid.layoutInfo.visibleItemsInfo.find { it.key == key }

    /** The viewer's title passes in front of the others, and those in front of what is fading in. */
    internal fun depth(key: Any): Float =
        when {
            !moving -> 0f
            key == focused -> 2f
            key in from -> 1f
            else -> 0f
        }
}

/** Goes on the outside of the grid item with this [key]. */
fun Modifier.slides(
    slide: GridSlide,
    key: Any,
): Modifier =
    layout { measurable, constraints ->
        val card = measurable.measure(constraints)
        layout(card.width, card.height) { card.place(0, 0, slide.depth(key)) }
    }.graphicsLayer {
        if (slide.progress == 1f) return@graphicsLayer
        val away = slide.away(slide.place(key) ?: return@graphicsLayer)
        if (away == null) {
            alpha = slide.progress
        } else {
            translationX = away.x
            translationY = away.y
        }
    }

/**
 * When [items] join or leave the middle of a [grid], slides the rest along and keeps the row of the [focused] one, by
 * its place in [items], where it is. Without one, a grid at its top stays there and shows what joined above.
 */
@Composable
fun <T> rememberGridSlide(
    grid: LazyGridState,
    items: List<T>,
    key: (T) -> Any,
    focused: () -> Int,
): GridSlide {
    val motion = LocalMotion.current
    val last = remember(grid) { arrayOfNulls<GridSlide>(1) }
    val slide =
        remember(grid, items) {
            Snapshot.withoutReadObservation {
                val before = last[0]?.size ?: 0
                val shown = grid.layoutInfo.visibleItemsInfo.filter { it.index < before }
                // A page added at the end moves nothing, and must not interrupt the viewer's own scrolling.
                val moved = shown.any { it.key != items.getOrNull(it.index)?.let(key) }
                if (moved) grid.hold(items, key, focused())
                val from =
                    if (moved && motion) {
                        shown.associate { it.key to it.offset.toOffset() + (last[0]?.away(it) ?: Offset.Zero) }
                    } else {
                        emptyMap()
                    }
                GridSlide(grid, items.size, from, items.getOrNull(focused())?.let(key))
            }
        }
    SideEffect { last[0] = slide }
    LaunchedEffect(slide) {
        if (slide.progress < 1f) animate(0f, 1f, animationSpec = tween(SLIDE)) { value, _ -> slide.progress = value }
    }
    return slide
}

private fun <T> LazyGridState.hold(
    items: List<T>,
    key: (T) -> Any,
    focused: Int,
) {
    val layout = layoutInfo
    val id = items.getOrNull(focused)?.let(key)
    val item = layout.visibleItemsInfo.find { it.key == id }
    if (item != null) {
        // A scroll that was still bringing the item in stops here, so finish its work.
        val lowest = (layout.viewportEndOffset - layout.afterContentPadding - item.size.height).coerceAtLeast(0)
        val top = if (isScrollInProgress) item.offset.y.coerceIn(0, lowest) else item.offset.y
        requestScrollToItem(focused, -top)
    } else if (id == null && firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0) {
        requestScrollToItem(0)
    }
}

/** A flat set of results. A search keeps the query focused unless returning to a result. */
@Composable
fun <T> PosterGrid(
    items: List<T>,
    id: (T) -> String,
    title: (T) -> String,
    subtitle: (T) -> String?,
    poster: (T) -> String?,
    focus: String?,
    onPoster: (ImageBitmap?) -> Unit,
    onOpen: (T) -> Unit,
    modifier: Modifier = Modifier,
    onHold: @Composable (T) -> (() -> Unit)? = { null },
    dimmed: (T) -> Boolean = { false },
    onNearEnd: (() -> Unit)? = null,
) {
    val target = remember(items, focus) { items.indexOfFirst { id(it) == focus } }
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = target.coerceAtLeast(0))
    PrefetchArtwork(grid) { items.getOrNull(it)?.let(poster) }
    val requester = remember { FocusRequester() }
    // Only follow a Watchlist replacement if the user hasn't already left the original card.
    var followTarget by remember { mutableStateOf(true) }
    var placed by remember(focus) { mutableStateOf(!followTarget) }
    // By title and not by place, so the next page of results doesn't lose a card whose poster is still on its way.
    var selected by remember(items.firstOrNull()?.let(id), focus) {
        mutableStateOf(items.getOrNull(target.coerceAtLeast(0))?.let(id))
    }
    CatalogGrid(grid, modifier.fillMaxSize()) { rows ->
        itemsIndexed(items, key = { _, item -> id(item) }) { index, item ->
            if (onNearEnd != null && index >= items.size - 8) {
                LaunchedEffect(items.size, onNearEnd) { onNearEnd() }
            }
            val url = remember(item, poster) { poster(item) }
            var image by remember(url) { mutableStateOf<ImageBitmap?>(null) }
            val start = if (index == target) Modifier.focusRequester(requester) else Modifier
            CatalogPoster(
                title = title(item),
                subtitle = subtitle(item),
                url = url,
                asRow = rows,
                dimmed = dimmed(item),
                onClick = { onOpen(item) },
                onLongClick = onHold(item),
                focusModifier =
                    start.onFocusChanged {
                        if (index == target) followTarget = it.isFocused
                        if (it.isFocused) {
                            selected = id(item)
                            onPoster(image)
                        }
                    },
                onImage = {
                    image = it
                    if (id(item) == selected) onPoster(it)
                },
            )
            if (index == target) LaunchedEffect(Unit) { if (!placed) placed = requester.requestFocus() }
        }
    }
}
