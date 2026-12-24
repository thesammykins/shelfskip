package com.sammykins.player.core.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

@Immutable
data class HomeArrival(
    val serverName: String,
    /** Present until the poster has actually opened, even for an already signed-in viewer. */
    val onFirstReveal: (() -> Unit)?,
    /** Present when Home should wait behind a wall of its posters until they are saved. Called once the wall shows. */
    val onWall: (() -> Unit)? = null,
) {
    val setup get() = onWall != null
}

internal class Landing(
    val image: ImageBitmap,
    val bounds: Rect,
    val expanded: Boolean,
)

/** The shelves supply their actual crops and positions. A second request could miss the opening beat. */
class FirstFrame internal constructor() {
    internal class Card(
        val id: String,
        val expanded: Boolean,
        val image: () -> ImageBitmap?,
    )

    internal val cards = mutableMapOf<LayoutCoordinates, Card>()
    internal var root: LayoutCoordinates? = null

    internal fun pick(): Landing? {
        val parent = root?.takeIf { it.isAttached } ?: return null
        val ready = mutableMapOf<String, Landing>()
        for ((position, card) in cards) {
            if (!position.isAttached || card.id in ready) continue
            val bitmap = card.image() ?: continue
            val bounds = parent.localBoundingBoxOf(position, clipBounds = false)
            val visible = parent.localBoundingBoxOf(position)
            if (visible.isEmpty || visible.width < bounds.width - 1 || visible.height < bounds.height - 1) continue
            ready[card.id] = Landing(bitmap, bounds, card.expanded)
        }
        // The first item on Home, so the picture lands where the viewer starts.
        return ready.values.minWithOrNull(compareBy({ it.bounds.top }, { it.bounds.left }))
    }
}

fun Modifier.openingArtwork(
    frame: FirstFrame?,
    id: String,
    expanded: Boolean = false,
    image: () -> ImageBitmap?,
): Modifier {
    if (frame == null) return this
    return onGloballyPositioned { frame.cards[it] = FirstFrame.Card(id, expanded, image) }
}

private val SetupLimit = 15.seconds

/** Home mounts once under the connection screen, so neither its initial focus nor a saved scroll moves. */
@Composable
fun OpeningHome(
    arrival: HomeArrival?,
    loading: Boolean,
    hasTitles: Boolean,
    cacheOnly: Boolean,
    modifier: Modifier = Modifier,
    /** Poster URLs for each shelf, in order. */
    posters: List<List<String>> = emptyList(),
    /** False while more shelves are still being listed. */
    complete: Boolean = !loading,
    content: @Composable (FirstFrame?) -> Unit,
) {
    var opening by remember { mutableStateOf(arrival) }
    val wall = remember { if (arrival?.setup == true) SetupWall() else null }
    val deadline = remember { TimeSource.Monotonic.markNow() + SetupLimit }
    val welcome = opening
    val motion = LocalMotion.current
    val feedback = PlayerTheme.feedback

    fun close() {
        opening = null
        feedback.stop()
    }

    // Skipping the wait still opens into Home. Skipping again, or before there is a Home, just closes.
    fun skip() {
        if (wall?.waiting == true && !loading) wall.waiting = false else close()
    }

    val frames =
        if (welcome != null &&
            if (motion) {
                (welcome.onFirstReveal != null || welcome.setup) && PlayerTheme.hasPosterBackground
            } else {
                cacheOnly
            }
        ) {
            remember { FirstFrame() }
        } else {
            null
        }
    // Also consume the release if OK spans the last frame. It must never reach Play underneath.
    var held by remember { mutableStateOf<Key?>(null) }
    val keys =
        if (welcome == null && held == null) {
            Modifier
        } else {
            Modifier
                .onPreviewKeyEvent {
                    if (it.key == held) {
                        if (it.type == KeyEventType.KeyUp) held = null
                        return@onPreviewKeyEvent true
                    }
                    if (welcome == null || it.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (it.key) {
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.Spacebar,
                        Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown,
                        -> {
                            held = it.key
                            val direction =
                                it.key == Key.DirectionLeft || it.key == Key.DirectionRight ||
                                    it.key == Key.DirectionUp || it.key == Key.DirectionDown
                            if (wall?.waiting != true || !direction) skip()
                            true
                        }

                        else -> {
                            false
                        }
                    }
                }
        }
    val cover =
        if (welcome == null) {
            keys
        } else {
            keys.clearAndSetSemantics {
                contentDescription =
                    if (wall?.waiting == true) {
                        "Setting up ${welcome.serverName}"
                    } else {
                        "Connecting to ${welcome.serverName}"
                    }
                onClick(if (wall?.waiting == true) "Skip" else "Skip welcome") {
                    skip()
                    true
                }
            }
        }
    Box(modifier.then(cover)) {
        CompositionLocalProvider(LocalPendingArtwork provides wall?.cards, LocalHomeArtwork provides true) {
            content(frames)
        }
        if (welcome != null) {
            val elapsed = remember { Animatable(0f) }
            val opacity = remember { Animatable(1f) }
            var landing by remember { mutableStateOf<Landing?>(null) }
            LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { close() }
            LaunchedEffect(Unit) { welcome.onWall?.invoke() }
            LaunchedEffect(loading, frames, motion) {
                if (loading) return@LaunchedEffect
                if (wall != null) {
                    if (hasTitles) {
                        withTimeoutOrNull(deadline - TimeSource.Monotonic.markNow()) {
                            snapshotFlow { !wall.waiting || wall.ready }.first { it }
                        }
                    }
                    wall.waiting = false
                }
                if (frames != null && !motion) {
                    // Cover the first disk decode, but never wait for Plex on a cache miss.
                    withTimeoutOrNull(100L) {
                        withFrameNanos { }
                        val hero = frames.cards.values.firstOrNull { it.expanded }
                        if (hero != null) snapshotFlow { hero.image() != null }.first { it }
                    }
                } else if (frames != null) {
                    // Sample once at the end of the mark's gather. Later decodes never restart it.
                    withFrameNanos { }
                    if (frames.cards.isNotEmpty()) {
                        elapsed.animateTo(160f, tween(160, easing = LinearEasing))
                        landing = frames.pick()
                    }
                }
                if (opening == null) return@LaunchedEffect
                if (landing != null && motion) {
                    feedback.arrive(reveal = true)
                    elapsed.animateTo(920f, tween(760, easing = LinearEasing))
                    welcome.onFirstReveal?.invoke()
                } else if (motion) {
                    if (hasTitles) feedback.arrive(reveal = false)
                    opacity.animateTo(0f, tween(160))
                }
                opening = null
            }
            CatalogTheme(landing?.image) {
                ArrivalScreen(
                    server = welcome.serverName,
                    modifier =
                        Modifier
                            .onGloballyPositioned { frames?.root = it }
                            .pointerInput(Unit) { detectTapGestures { if (wall?.waiting != true) skip() } }
                            .graphicsLayer { alpha = opacity.value * (1f - smooth(elapsed.value, 700f, 920f)) },
                    landing = landing,
                    elapsed = { elapsed.value },
                    wall = wall,
                    posters = {
                        if (wall != null) {
                            CompositionLocalProvider(LocalHomeArtwork provides true) {
                                SetupPosters(
                                    wall,
                                    posters,
                                    complete,
                                    cacheOnly,
                                    Modifier.graphicsLayer { alpha = 1f - smooth(elapsed.value, 0f, 300f) },
                                )
                            }
                        }
                    },
                    onSkip = ::skip,
                )
            }
        }
    }
}

@Composable
fun Connecting(
    server: String?,
    modifier: Modifier = Modifier,
) {
    ArrivalScreen(server, null, modifier) { 0f }
}

@Composable
internal fun ArrivalScreen(
    server: String?,
    landing: Landing?,
    modifier: Modifier = Modifier,
    wall: SetupWall? = null,
    posters: @Composable () -> Unit = {},
    onSkip: () -> Unit = {},
    elapsed: () -> Float,
) {
    val art = PlayerTheme.hasPosterBackground
    val moving = LocalMotion.current && art
    val phase =
        if (moving) {
            rememberInfiniteTransition(label = "Connecting").animateFloat(
                0f,
                1530f,
                infiniteRepeatable(tween(1530, easing = LinearEasing), RepeatMode.Restart),
                label = "Shelfskip",
            )
        } else {
            null
        }
    val colors = PlayerTheme.colors
    val markWidth = if (touch()) 55.dp else 60.dp
    var mark by remember { mutableStateOf(Offset.Zero) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val label = Modifier.graphicsLayer { alpha = 1f - smooth(elapsed(), 0f, 108f) }
    PlayerBackground(modifier) {
        posters()
        Box(
            Modifier
                .fillMaxSize()
                .onGloballyPositioned { origin = it.positionInRoot() }
                .drawWithCache {
                    val sky =
                        Brush.radialGradient(
                            listOf(colors.primaryContainer.copy(alpha = 0.38f), Color.Transparent),
                            center = Offset(size.width * 0.58f, size.height * 0.11f),
                            radius = size.maxDimension * 0.72f,
                        )
                    val symbol = OpeningMark(markWidth.toPx() / 36, landing)
                    onDrawWithContent {
                        if (art && wall == null) drawRect(sky, alpha = 1f - smooth(elapsed(), 60f, 565f))
                        drawContent()
                        with(symbol) { draw(mark - origin, colors.primary, phase?.value ?: 0f, elapsed()) }
                    }
                }.catalogInsets(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spacer(
                        Modifier.size(markWidth, 52.dp).onGloballyPositioned {
                            mark = it.positionInRoot() + Offset(it.size.width / 2f, it.size.height / 2f)
                        },
                    )
                    Text(
                        "Shelfskip",
                        label,
                        style = PlayerTheme.type.hero,
                        maxLines = 1,
                        autoSize = TextAutoSize.StepBased(18.sp, 36.sp),
                    )
                }
                LinearWavyProgressIndicator(
                    progress = { wall?.progress ?: 1f },
                    modifier =
                        label.size(114.dp, 12.dp).clearAndSetSemantics {
                            progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
                        },
                    amplitude = { 1f },
                    wavelength = 26.dp,
                    waveSpeed = if (moving) 28.dp else 0.dp,
                    stopSize = 0.dp,
                )
                if (server != null) {
                    PlayerText(
                        if (wall?.tiles?.isNotEmpty() == true) "Setting up $server" else "Connecting to $server",
                        label,
                        style = PlayerTheme.type.bodyLarge.copy(textAlign = TextAlign.Center),
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
            }
            if (wall?.waiting == true) {
                SkipSetup(onSkip, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))
            }
        }
    }
}
