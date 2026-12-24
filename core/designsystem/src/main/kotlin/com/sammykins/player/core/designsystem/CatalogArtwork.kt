package com.sammykins.player.core.designsystem

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.BitmapImage
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.compose.rememberAsyncImagePainter
import coil3.decode.DataSource
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision

@Composable
internal fun rememberThumbnailRequest(
    url: String,
    cacheOnly: Boolean,
    size: IntSize? = null,
): ImageRequest {
    val context = LocalContext.current
    // Keep successful requests intact when Plex connects. Only cache misses need a network retry.
    var cacheHit by remember(context, url, size) { mutableStateOf(false) }
    val offline = cacheOnly || cacheHit
    val home = LocalHomeArtwork.current
    return remember(context, url, offline, size, home) {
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
        rememberThumbnailRequest(url, cacheOnly),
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
                rememberThumbnailRequest(url, cacheOnly, size),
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
) {
    val picture = if (dimmed) Modifier.alpha(0.35f) else Modifier
    val label = if (subtitle == null) title else "$title, $subtitle"
    val target = focusModifier.fillMaxWidth().semantics { contentDescription = label }
    if (asRow) {
        val shape = RoundedCornerShape(10.dp)
        val colors = MaterialTheme.colorScheme
        ClickSurface(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = modifier.then(target),
            cue = Cue.Open,
            shape = clickShape(shape),
            colors = clickColors(Color.Transparent, colors.onSurface, colors.inverseSurface, colors.inverseOnSurface),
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
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val visual = Modifier.clearAndSetSemantics {}
                        PlayerText(title, visual, style = PlayerTheme.type.label)
                        if (subtitle != null) PlayerText(subtitle, visual, style = PlayerTheme.type.caption)
                    }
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
                constraints.maxWidth < 2 * (minimum.roundToPx() + horizontalPadding.roundToPx()) + gap.roundToPx()
            }
        val rows = list || (touch() && narrow)
        LazyVerticalGrid(
            columns = GridCells.Adaptive(if (list) ListColumn else minimum),
            state = state,
            modifier = Modifier.frostedEdges(state, vertical = true),
            contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(if (list) 8.dp else 20.dp),
        ) { content(rows) }
    }
}

private val ListColumn = 340.dp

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
    var selected by remember(items) { mutableStateOf(target.coerceAtLeast(0)) }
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
                focusModifier =
                    start.onFocusChanged {
                        if (index == target) followTarget = it.isFocused
                        if (it.isFocused) {
                            selected = index
                            onPoster(image)
                        }
                    },
                onImage = {
                    image = it
                    if (index == selected) onPoster(it)
                },
            )
            if (index == target) LaunchedEffect(Unit) { if (!placed) placed = requester.requestFocus() }
        }
    }
}
