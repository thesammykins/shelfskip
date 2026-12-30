package com.sammykins.player.core.designsystem

import android.view.View
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
internal fun MoreMenu(
    destinations: List<NavDestination>,
    selected: Int,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit,
) = SideMenu(onDismiss, if (touch()) Alignment.BottomStart else Alignment.BottomEnd) {
    MoreRows(destinations, selected, onSelect)
}

/** A menu over the page: a panel in a bottom corner, as tall as its rows, or a sheet from the bottom of a phone. */
@Composable
internal fun SideMenu(
    onDismiss: () -> Unit,
    corner: Alignment = Alignment.BottomEnd,
    content: @Composable () -> Unit,
) = CornerWindow(onDismiss, corner) { sheet ->
    if (sheet) content() else Panel(Modifier.width(380.dp), level = PanelLevel.High, content = content)
}

/** Slides [content] into a bottom corner, or into a sheet on a phone. A null [onDismiss] holds it open. */
@Suppress("ktlint:compose:content-slot-reused") // One window or the other, never both.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CornerWindow(
    onDismiss: (() -> Unit)?,
    corner: Alignment = Alignment.BottomEnd,
    content: @Composable (sheet: Boolean) -> Unit,
) {
    val feedback = PlayerTheme.feedback
    val dismiss = {
        if (onDismiss != null) {
            feedback.play(Cue.Back)
            onDismiss()
        }
    }
    val page = LocalView.current
    val window = LocalWindowInfo.current.containerDpSize
    if (touch() && useBottomBar(window.width, window.height)) {
        val state =
            rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
            )
        val scope = rememberCoroutineScope()
        val hidden = {
            dismiss()
            // The sheet has already hidden. If that only went back a step, bring it up again.
            scope.launch {
                repeat(2) { withFrameNanos {} }
                state.show()
            }
            Unit
        }
        ModalBottomSheet(
            onDismissRequest = hidden,
            // Covers Material's scrim, which closes on any drag that ends over it.
            modifier =
                Modifier
                    .fillMaxSize()
                    .closeOnTap(
                        onDismiss,
                        outside = {
                            val half = minOf(size.width / 2f, BottomSheetDefaults.SheetMaxWidth.toPx() / 2)
                            it.y < state.requireOffset() || abs(it.x - size.width / 2f) > half
                        },
                    ) {
                        if (onDismiss != null) {
                            scope.launch { state.hide() }.invokeOnCompletion { if (!state.isVisible) hidden() }
                        }
                    }.wrapContentSize(Alignment.TopCenter),
            sheetState = state,
            sheetGesturesEnabled = onDismiss != null,
            properties = ModalBottomSheetProperties(onDismiss != null, onDismiss != null),
        ) {
            KeepBarsHidden(page)
            Box(Modifier.nestedScroll(remember { ScrollOnly() }).freshPresses()) { content(true) }
        }
        return
    }
    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        KeepBarsHidden(page)
        FeedbackWindow {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Box(Modifier.matchParentSize().closeOnTap(onDismiss) { dismiss() })
                val visible = remember { MutableTransitionState(false).apply { targetState = true } }
                val from = if (corner == Alignment.BottomStart) -1 else 1
                AnimatedVisibility(
                    visibleState = visible,
                    modifier = Modifier.align(corner),
                    enter = slideInHorizontally { from * it },
                ) {
                    content(false)
                }
            }
        }
    }
}

/** Taps [outside] a pop-up. A drag, such as one from the screen's edge to show the system bars, isn't a tap. */
internal fun Modifier.closeOnTap(
    key: Any?,
    outside: PointerInputScope.(Offset) -> Boolean = { true },
    onTap: () -> Unit,
) = pointerInput(key) {
    awaitEachGesture {
        val down = awaitFirstDown()
        if (!outside(down.position)) return@awaitEachGesture
        do {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            val moved = (change.position - down.position).getDistance()
            if (change.isConsumed || moved > viewConfiguration.touchSlop) return@awaitEachGesture
        } while (change.pressed)
        onTap()
    }
}

/** A full-screen window brings back the system bars [page] has hidden, such as over a film, unless it hides them too. */
@Composable
internal fun KeepBarsHidden(page: View) {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    DisposableEffect(window) {
        val insets = ViewCompat.getRootWindowInsets(page)
        val bars = listOf(WindowInsetsCompat.Type.statusBars(), WindowInsetsCompat.Type.navigationBars())
        val hidden = bars.filter { insets?.isVisible(it) == false }
        if (hidden.isNotEmpty()) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hidden.forEach(controller::hide)
        }
        onDispose {}
    }
}

/** Keeps what is left of a swipe that scrolled a list from closing its sheet. One that starts at the top still can. */
private class ScrollOnly : NestedScrollConnection {
    private var scrolled = false

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (source == NestedScrollSource.UserInput && consumed.y != 0f) scrolled = true
        return if (scrolled) available else Offset.Zero
    }

    override suspend fun onPostFling(
        consumed: Velocity,
        available: Velocity,
    ): Velocity {
        val keep = scrolled
        scrolled = false
        return if (keep) available else Velocity.Zero
    }
}

@Composable
internal fun MoreRows(
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val initial = selected.takeIf { it in destinations.indices } ?: 0
    val focus = remember { FocusRequester() }
    val profile = LocalDisplayProfile.current
    Column(
        Modifier.semantics { paneTitle = "More" }.panelScroll().padding(
            horizontal = if (touch()) 16.dp else profile.safeHorizontal,
            vertical = if (touch()) 12.dp else profile.safeVertical,
        ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        destinations.forEachIndexed { index, destination ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NavItem(
                    destination,
                    selected = index == selected,
                    onClick = { onSelect(index) },
                    labelled = true,
                    modifier =
                        Modifier
                            .weight(1f)
                            .heightIn(min = 56.dp)
                            .then(if (index == initial) Modifier.focusRequester(focus) else Modifier),
                )
                destination.onPin?.let { pin ->
                    ToolbarButton(
                        if (destination.pinned) PlayerIcons.Pin else PlayerIcons.PinOutline,
                        label = null,
                        onClick = pin,
                        modifier = Modifier.semantics { toggleableState = ToggleableState(destination.pinned) },
                        contentDescription = "Keep ${destination.label} on the menu bar",
                        cue = Cue.Tap,
                    )
                }
            }
        }
    }
    LaunchedEffect(initial) { focus.requestFocus() }
}
