@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package com.sammykins.player.core.designsystem

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * The player on a touch screen: edge to edge with the system bars hidden,
 * gestures over the film, and on a foldable half open flat on a table, the film above the hinge and
 * the controls below it. None of it runs under a remote.
 */

/** How far one drag across the whole film scrubs. */
const val SCRUB_ACROSS_MS = 5 * 60_000L

/**
 * What the film does under a finger. A tap shows or hides the controls; a double tap on the left
 * or right side skips back or forward; a sideways drag scrubs by [SCRUB_ACROSS_MS] per screen
 * width, reported as [onScrub] with the fraction of the width dragged so far. [onScrubEnd] receives
 * whether the drag finished or was cancelled by the system.
 */
@Immutable
class PlayerGestures(
    val onTap: () -> Unit,
    val onTapRelease: () -> Unit,
    val onSkip: (forward: Boolean) -> Unit,
    val onScrub: (Float) -> Unit,
    val onScrubEnd: (commit: Boolean) -> Unit,
    val gestureKey: Int,
    val skips: SkipSignal,
    val onSwipeDown: (() -> Unit)? = null,
    /** Changes a level by part of the screen's height and returns where it is now. Replaces [onSwipeDown]. */
    val onLevel: ((Level, Float) -> Float?)? = null,
    /** Two fingers moved apart, or together. */
    val onPinch: ((apart: Boolean) -> Unit)? = null,
)

enum class Level { Brightness, Volume }

/** The top and bottom of a horizontal hinge, in window pixels, while a foldable is half open flat. */
internal class Hinge(
    val top: Int,
    val bottom: Int,
)

internal val LocalHinge = compositionLocalOf<Hinge?> { null }

/**
 * Whether the player's controls stay on screen, beside the film rather than over it, such as on a
 * foldable half open flat on a table. A player keeps its position current while they do.
 */
@Composable
fun dockPinned(): Boolean = LocalHinge.current != null

@Composable
internal fun rememberHinge(): Hinge? {
    val context = LocalContext.current
    val activity = remember(context) { context.activity() } ?: return null
    val layout by remember(activity) { WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity) }
        .collectAsState(null)
    val fold =
        layout?.displayFeatures?.filterIsInstance<FoldingFeature>()?.firstOrNull {
            it.state == FoldingFeature.State.HALF_OPENED && it.orientation == FoldingFeature.Orientation.HORIZONTAL
        } ?: return null
    return remember(fold.bounds) { Hinge(fold.bounds.top, fold.bounds.bottom) }
}

private fun Context.activity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.activity()
        else -> null
    }

internal class Skip(
    val forward: Boolean,
    val ms: Long,
)

/** A skip to show on its side of the film, from a double tap, an arrow key or a dock button. Skips in a row add up. */
@Stable
class SkipSignal {
    internal var current by mutableStateOf<Skip?>(null)

    fun show(
        forward: Boolean,
        ms: Long,
    ) {
        current = Skip(forward, (current?.takeIf { it.forward == forward }?.ms ?: 0) + ms)
    }

    fun clear() {
        current = null
    }
}

/** Takes [gestures] over the film and shows each skip on its side. */
@Composable
internal fun GestureLayer(
    gestures: PlayerGestures,
    modifier: Modifier = Modifier,
) {
    val current by rememberUpdatedState(gestures)
    var level by remember { mutableStateOf<Pair<Level, Float>?>(null) }
    var changing by remember { mutableStateOf(false) }
    Box(
        modifier
            .fillMaxSize()
            .pointerInput(gestures.gestureKey) { detectPinch { current.onPinch?.invoke(it) } }
            .pointerInput(gestures.gestureKey) {
                detectTapGestures(
                    // Disarm Back immediately, before the wait for a possible second tap.
                    onPress = { if (tryAwaitRelease()) current.onTapRelease() },
                    onTap = { current.onTap() },
                    onDoubleTap = { offset ->
                        val side = offset.x / size.width
                        if (side in 0.4f..0.6f) {
                            current.onTap()
                        } else {
                            current.onSkip(side > 0.6f)
                        }
                    },
                )
            }.windowInsetsPadding(WindowInsets.systemGestures.only(WindowInsetsSides.Horizontal))
            .pointerInput(gestures.gestureKey) {
                var horizontal: Boolean? = null
                var dragged = 0f
                var side: Level? = null
                val threshold = 64.dp.toPx()
                // Android's own edge swipes start here.
                val edge = 48.dp.toPx()
                detectDragGestures(
                    onDragStart = {
                        horizontal = null
                        dragged = 0f
                        side =
                            when {
                                it.y < edge || it.y > size.height - edge -> null
                                it.x < size.width / 2 -> Level.Brightness
                                else -> Level.Volume
                            }
                    },
                    onDragEnd = {
                        changing = false
                        if (horizontal == true) {
                            current.onScrubEnd(true)
                        } else if (current.onLevel == null && dragged >= threshold) {
                            current.onSwipeDown?.invoke()
                        }
                    },
                    onDragCancel = {
                        changing = false
                        if (horizontal == true) current.onScrubEnd(false)
                    },
                ) { change, amount ->
                    change.consume()
                    // Lock the axis once past touch slop. A scrub that curves down must never pin the player.
                    if (horizontal == null &&
                        amount.getDistanceSquared() > 0
                    ) {
                        horizontal = abs(amount.x) >= abs(amount.y)
                    }
                    if (horizontal == true) {
                        dragged += amount.x
                        current.onScrub(dragged / size.width)
                    } else {
                        dragged += amount.y
                        val kind = side ?: return@detectDragGestures
                        val now = current.onLevel?.invoke(kind, -amount.y / size.height) ?: return@detectDragGestures
                        level = kind to now
                        changing = true
                    }
                }
            },
    ) {
        SkipAmount(gestures.skips, 700)
        LevelBar(level, changing)
    }
}

/** Reports once per gesture, and keeps a second finger from scrubbing. */
private suspend fun PointerInputScope.detectPinch(onPinch: (apart: Boolean) -> Unit) =
    awaitEachGesture {
        var spread = 0f
        var told = false
        do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val fingers = event.changes.filter { it.pressed }
            if (fingers.size >= 2) {
                val distance = (fingers[0].position - fingers[1].position).getDistance()
                if (spread == 0f) spread = distance
                if (!told && (distance > spread * 1.2f || distance < spread / 1.2f)) {
                    told = true
                    onPinch(distance > spread)
                }
                event.changes.forEach { it.consume() }
            }
        } while (fingers.isNotEmpty())
    }

/** The level a swipe is changing, beside the finger, for a moment after it lifts. */
@Composable
private fun LevelBar(
    level: Pair<Level, Float>?,
    changing: Boolean,
) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(changing) {
        if (!changing) delay(500)
        visible = changing
    }
    AnimatedVisibility(
        visible && level != null,
        Modifier.fillMaxSize(),
        enter = fadeIn(PlayerTheme.effects()),
        exit = fadeOut(PlayerTheme.effects()),
    ) {
        val (kind, value) = level ?: return@AnimatedVisibility
        val ink = MaterialTheme.colorScheme.onSurface
        Box(Modifier.fillMaxSize().padding(horizontal = 32.dp)) {
            Box(
                Modifier
                    .align(
                        if (kind == Level.Volume) AbsoluteAlignment.CenterRight else AbsoluteAlignment.CenterLeft,
                    ).size(width = 48.dp, height = 176.dp)
                    .clip(Pill)
                    .background(Color.Black.copy(alpha = 0.6f))
                    .background(ink.copy(alpha = 0.12f)),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Box(Modifier.fillMaxWidth().fillMaxHeight(value).background(ink.copy(alpha = 0.35f)))
                Icon(
                    if (kind == Level.Volume) PlayerIcons.Volume else PlayerIcons.Brightness,
                    contentDescription = null,
                    Modifier.padding(bottom = 12.dp),
                    tint = ink,
                )
            }
        }
    }
}

private fun amount(ms: Long): String {
    val seconds = ms / 1000
    val rest = seconds % 60
    return when {
        seconds < 60 -> "$seconds s"
        rest == 0L -> "${seconds / 60} m"
        else -> "${seconds / 60} m $rest s"
    }
}

/** How far the film just skipped, on the side it skipped towards, for [hold] ms after the last skip. */
@Composable
internal fun SkipAmount(
    skips: SkipSignal,
    hold: Long,
) {
    val skip = skips.current
    var shown by remember { mutableStateOf<Skip?>(null) }
    if (skip != null) shown = skip
    LaunchedEffect(skip) {
        delay(hold)
        skips.current = null
    }
    AnimatedVisibility(
        skip != null,
        Modifier.fillMaxSize(),
        enter = fadeIn(PlayerTheme.effects()),
        exit = fadeOut(PlayerTheme.effects()),
    ) {
        val last = shown ?: return@AnimatedVisibility
        val ink = MaterialTheme.colorScheme.onSurface
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .align(if (last.forward) AbsoluteAlignment.CenterRight else AbsoluteAlignment.CenterLeft)
                    .fillMaxHeight()
                    .fillMaxWidth(0.4f)
                    .background(
                        Brush.radialGradient(0f to ink.copy(alpha = 0.22f), 1f to ink.copy(alpha = 0f)),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.background(Color.Black.copy(alpha = 0.6f), Pill)) {
                    PlayerText(
                        (if (last.forward) "+" else "−") + amount(last.ms),
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = PlayerTheme.type.readout,
                        color = ink,
                    )
                }
            }
        }
    }
}

/**
 * The player on a touch screen. Flat, the film fills the window under [gestures] and the dock fades
 * in over its foot. On a foldable half open flat on a table, the film sits above the hinge and the
 * dock stays below it, so nothing covers the picture or folds across the crease. A [notice] sits
 * centred over the film, and in tabletop takes the dock's place until it goes.
 */
@Composable
internal fun TouchPlayerShell(
    dockVisible: Boolean,
    video: @Composable () -> Unit,
    dock: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    sheet: (@Composable () -> Unit)? = null,
    corner: @Composable () -> Unit = {},
    gestures: PlayerGestures? = null,
    notice: (@Composable () -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    videoOnly: Boolean = false,
    touchLocked: Boolean = false,
    onTouchLockChange: ((Boolean) -> Unit)? = null,
    onCast: (() -> Unit)? = null,
    onPictureInPicture: (() -> Unit)? = null,
    hiddenControls: (@Composable () -> Unit)? = null,
    keepAwake: Boolean = true,
) {
    val hinge = rememberHinge().takeUnless { videoOnly }
    val view = LocalView.current
    DisposableEffect(view, keepAwake) {
        view.keepScreenOn = keepAwake
        onDispose { view.keepScreenOn = false }
    }
    // Movable, so the dock keeps its state as the device folds into tabletop or opens flat again.
    val currentDock by rememberUpdatedState(dock)
    val movableDock = remember { movableContentOf { currentDock() } }
    val colors = MaterialTheme.colorScheme
    var top by remember { mutableIntStateOf(0) }
    CompositionLocalProvider(LocalHinge provides hinge, LocalContentColor provides colors.onSurface) {
        Box(modifier.fillMaxSize().background(Color.Black).onPlaced { top = it.positionInWindow().y.roundToInt() }) {
            val filmHeight = with(LocalDensity.current) { hinge?.let { (it.top - top).coerceAtLeast(0).toDp() } }
            val belowHinge = with(LocalDensity.current) { hinge?.let { (it.bottom - top).coerceAtLeast(0).toDp() } }
            Box(if (filmHeight != null) Modifier.fillMaxWidth().height(filmHeight) else Modifier.fillMaxSize()) {
                video()
                hiddenControls?.invoke()
                if (!videoOnly && !touchLocked) {
                    if (gestures != null) GestureLayer(gestures)
                    Box(
                        Modifier
                            .align(
                                Alignment.BottomEnd,
                            ).windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(16.dp),
                    ) {
                        corner()
                    }
                    if (notice != null) {
                        Popover(Modifier.align(Alignment.Center), notice)
                    }
                }
            }
            if (videoOnly) return@Box
            if (touchLocked) {
                if (onTouchLockChange != null) {
                    FilledTonalButton(
                        onClick = { onTouchLockChange(false) },
                        modifier =
                            Modifier
                                .align(
                                    Alignment.TopEnd,
                                ).windowInsetsPadding(WindowInsets.safeDrawing)
                                .padding(16.dp),
                    ) { PlayerText("Unlock") }
                }
                return@Box
            }
            if (belowHinge != null) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(top = belowHinge)
                        .background(colors.surfaceContainerLowest)
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                        ).padding(16.dp),
                    contentAlignment = Alignment.TopCenter,
                ) { if (notice == null) movableDock() }
            } else {
                AnimatedVisibility(
                    visible = dockVisible,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                    enter = fadeInFocused(),
                    exit = fadeOut(PlayerTheme.effects()),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    0.4f to Scrim.copy(alpha = 0.55f),
                                    1f to Scrim,
                                ),
                            ).windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                            ).padding(start = 24.dp, end = 24.dp, bottom = 24.dp, top = 64.dp),
                    ) { movableDock() }
                }
            }
            if (sheet != null) {
                Popover(Modifier.align(Alignment.CenterEnd), sheet)
            }
            if (onTouchLockChange != null && sheet == null && notice == null && (dockVisible || hinge != null)) {
                Row(
                    Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (onCast != null) {
                        FilledTonalIconButton(onClick = onCast, modifier = Modifier.size(48.dp)) {
                            Icon(PlayerIcons.Cast, contentDescription = PlayerIcons.Cast.name)
                        }
                    }
                    if (onPictureInPicture != null) {
                        FilledTonalIconButton(onClick = onPictureInPicture, modifier = Modifier.size(48.dp)) {
                            Icon(PlayerIcons.PictureInPicture, contentDescription = PlayerIcons.PictureInPicture.name)
                        }
                    }
                    FilledTonalIconButton(onClick = { onTouchLockChange(true) }, modifier = Modifier.size(48.dp)) {
                        Icon(PlayerIcons.LockTouch, contentDescription = PlayerIcons.LockTouch.name)
                    }
                }
            }
            if (onClose != null && notice == null) {
                AnimatedVisibility(
                    // A sheet on a narrow screen can reach the top, where this would cover its name. It has its own.
                    visible = if (sheet != null) !compactWidth() else dockVisible || hinge != null,
                    modifier =
                        Modifier.align(Alignment.TopStart).windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
                    enter = fadeIn(PlayerTheme.effects()),
                    exit = fadeOut(PlayerTheme.effects()),
                ) {
                    FilledTonalIconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                        Icon(PlayerIcons.ClosePlayer, contentDescription = PlayerIcons.ClosePlayer.name)
                    }
                }
            }
        }
    }
}
