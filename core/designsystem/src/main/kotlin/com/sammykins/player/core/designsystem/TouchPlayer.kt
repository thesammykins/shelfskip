@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package com.sammykins.player.core.designsystem

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.View
import android.view.Window
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import android.view.WindowInsets as PlatformInsets

/*
 * The player on a touch screen: edge to edge with the system bars hidden, landscape on a phone,
 * gestures over the film, and on a foldable half open flat on a table, the film above the hinge and
 * the controls below it. None of it runs under a remote.
 */

/** How far one drag across the whole film scrubs. */
const val SCRUB_ACROSS_MS = 5 * 60_000L

/** How far a double tap on either side skips. */
const val SKIP_MS = 10_000L

/**
 * What the film does under a finger. A tap shows or hides the controls; a double tap on the left
 * or right side skips back or forward; a sideways drag scrubs by [SCRUB_ACROSS_MS] per screen
 * width, reported as [onScrub] with the fraction of the width dragged so far. [onScrubEnd] receives
 * whether the drag finished or was cancelled by the system.
 */
@Immutable
class PlayerGestures(
    val onTap: () -> Unit,
    val onSkip: (forward: Boolean) -> Unit,
    val onScrub: (Float) -> Unit,
    val onScrubEnd: (commit: Boolean) -> Unit,
)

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

/** Below this smallest width the window is a phone's, which plays films in landscape. */
private const val PHONE_SMALLEST_WIDTH_DP = 600

/**
 * Hides the status bar but leaves Android navigation available, turns a phone to landscape unless
 * it is propped flat as a tabletop, and keeps the screen on while the player shows.
 */
@Composable
internal fun ImmersivePlayback(landscape: Boolean) {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = view.context.activity()?.window ?: return@DisposableEffect onDispose {}
        window.statusBar(shown = false)
        onDispose { window.statusBar(shown = true) }
    }
    DisposableEffect(view, landscape) {
        val activity = view.context.activity() ?: return@DisposableEffect onDispose {}
        val before = activity.requestedOrientation
        if (landscape) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        onDispose { activity.requestedOrientation = before }
    }
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

private fun Window.statusBar(shown: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val controller = insetsController ?: return
        if (shown) {
            controller.show(PlatformInsets.Type.statusBars())
        } else {
            controller.hide(PlatformInsets.Type.statusBars())
        }
    } else {
        @Suppress("DEPRECATION")
        decorView.systemUiVisibility =
            if (shown) {
                decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_FULLSCREEN.inv()
            } else {
                decorView.systemUiVisibility or View.SYSTEM_UI_FLAG_FULLSCREEN
            }
    }
}

/** A double tap's skip, shown on its side of the film; taps in a row add up. */
private class Skip(
    val forward: Boolean,
    val times: Int,
)

/** Takes [gestures] over the film and shows each double tap's skip on its side. */
@Composable
internal fun GestureLayer(
    gestures: PlayerGestures,
    modifier: Modifier = Modifier,
) {
    val current by rememberUpdatedState(gestures)
    var skip by remember { mutableStateOf<Skip?>(null) }
    var shown by remember { mutableStateOf<Skip?>(null) }
    if (skip != null) shown = skip
    LaunchedEffect(skip) {
        delay(700)
        skip = null
    }
    Box(
        modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { current.onTap() },
                    onDoubleTap = { offset ->
                        val side = offset.x / size.width
                        if (side in 0.4f..0.6f) {
                            current.onTap()
                        } else {
                            val forward = side > 0.6f
                            current.onSkip(forward)
                            skip = Skip(forward, skip?.takeIf { it.forward == forward }?.times?.plus(1) ?: 1)
                        }
                    },
                )
            }.windowInsetsPadding(WindowInsets.systemGestures.only(WindowInsetsSides.Horizontal))
            .pointerInput(Unit) {
                var dragged = 0f
                detectHorizontalDragGestures(
                    onDragStart = { dragged = 0f },
                    onDragEnd = { current.onScrubEnd(true) },
                    onDragCancel = { current.onScrubEnd(false) },
                ) { change, amount ->
                    change.consume()
                    dragged += amount
                    current.onScrub(dragged / size.width)
                }
            },
    ) {
        AnimatedVisibility(
            skip != null,
            Modifier.fillMaxSize(),
            enter = fadeIn(PlayerTheme.effects()),
            exit = fadeOut(PlayerTheme.effects()),
        ) {
            val last = shown ?: return@AnimatedVisibility
            val round = RoundedCornerShape(percent = 50)
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .align(if (last.forward) Alignment.CenterEnd else Alignment.CenterStart)
                        .fillMaxHeight()
                        .fillMaxWidth(0.4f)
                        .background(
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                            if (last.forward) {
                                RoundedCornerShape(topStartPercent = 50, bottomStartPercent = 50)
                            } else {
                                RoundedCornerShape(topEndPercent = 50, bottomEndPercent = 50)
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    val seconds = last.times * SKIP_MS / 1000
                    Box(Modifier.background(Color.Black.copy(alpha = 0.6f), round)) {
                        PlayerText(
                            if (last.forward) "+$seconds s" else "−$seconds s",
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            style = PlayerTheme.type.label,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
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
) {
    val currentHinge = rememberHinge()
    val hinge = currentHinge.takeUnless { videoOnly }
    val compact = LocalConfiguration.current.smallestScreenWidthDp < PHONE_SMALLEST_WIDTH_DP
    var landscape by remember { mutableStateOf(compact && hinge == null) }
    // A tiny pinned window is not a phone layout. Re-read the real display when it expands.
    if (!videoOnly) landscape = compact && hinge == null
    ImmersivePlayback(landscape)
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
                        Box(Modifier.align(Alignment.Center).windowInsetsPadding(WindowInsets.safeDrawing)) { notice() }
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
                    enter = fadeIn(PlayerTheme.effects()),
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
                Box(
                    Modifier.align(Alignment.CenterEnd).windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
                ) { sheet() }
            }
            if (onTouchLockChange != null && sheet == null && notice == null && (dockVisible || hinge != null)) {
                FilledTonalIconButton(
                    onClick = { onTouchLockChange(true) },
                    modifier =
                        Modifier
                            .align(
                                Alignment.TopEnd,
                            ).windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(16.dp)
                            .size(48.dp),
                ) { Icon(PlayerIcons.LockTouch, contentDescription = PlayerIcons.LockTouch.name) }
            }
            if (onClose != null && notice == null) {
                AnimatedVisibility(
                    visible = dockVisible || sheet != null || hinge != null,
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
