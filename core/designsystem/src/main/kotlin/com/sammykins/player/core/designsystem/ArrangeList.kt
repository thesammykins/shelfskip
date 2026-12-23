package com.sammykins.player.core.designsystem

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** Shorter than Android's long press, so holding a row and then dragging feels like one movement. */
private const val HOLD_MS = 350L
private val Gap = 8.dp

/**
 * A short list people put in order. A finger drags a row by its handle, or holds the row and then drags. On a remote,
 * OK on the handle lifts the row, Up and Down move it, OK places it and Back returns it. [onArrange] gets the new
 * order once, when the row is placed.
 *
 * [scroll] belongs to the column around the list. The [open] row shows its [options], and [onClose] runs when a lift
 * needs them out of the way. [focus] leads to the open row, or to the first.
 */
@Composable
fun ArrangeList(
    ids: List<String>,
    name: (String) -> String,
    open: String?,
    onOpen: (String) -> Unit,
    onClose: () -> Unit,
    onArrange: (List<String>) -> Unit,
    scroll: ScrollState,
    focus: FocusRequester,
    label: @Composable (String) -> Unit,
    action: @Composable (String) -> Unit,
    modifier: Modifier = Modifier,
    options: @Composable (String) -> Unit,
) {
    val feedback = PlayerTheme.feedback
    val byKey = showsFocus()
    val scope = rememberCoroutineScope()
    val gap = with(LocalDensity.current) { Gap.toPx() }
    val spec = PlayerTheme.fastSpatial<Float>()
    val motion = PlayerTheme.motionEnabled
    val state = remember(scope, gap, motion) { Arranging(scope, gap, spec.takeIf { motion }) }
    val rows = state.shown(ids)
    val saved by rememberUpdatedState(ids)
    val opened by rememberUpdatedState(open)
    val close by rememberUpdatedState(onClose)
    val arrange by rememberUpdatedState(onArrange)

    fun place() {
        val placed = state.place() ?: return
        if (placed != saved) arrange(placed)
    }

    BackHandler(state.lifted != null) {
        feedback.play(Cue.Back)
        state.cancel(saved)
    }

    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    FollowEdges(state, scroll)
    Column(
        modifier
            .onPlaced { state.listTop = it.positionInParent().y }
            .onPreviewKeyEvent { event ->
                if (state.lifted == null || state.dragging) return@onPreviewKeyEvent false
                val by =
                    when (event.key) {
                        Key.DirectionUp -> -1
                        Key.DirectionDown -> 1
                        Key.DirectionLeft, Key.DirectionRight -> 0
                        else -> return@onPreviewKeyEvent false
                    }
                if (event.type == KeyEventType.KeyDown && by != 0 && state.move(by)) feedback.move(event)
                true
            }.pointerInput(state, rtl) {
                val side = ButtonHeight.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (state.lifted != null) {
                        // A touch while the keyboard holds a row only puts it down.
                        place()
                        return@awaitEachGesture
                    }
                    val id = state.rowAt(down.position.y, saved) ?: return@awaitEachGesture
                    val x = if (rtl) size.width - down.position.x else down.position.x
                    val start =
                        when {
                            x < side -> awaitVerticalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                            x < size.width - side -> awaitHold(down)
                            else -> null
                        } ?: return@awaitEachGesture
                    // Options above the finger stay open: closing them would pull the list out from under it.
                    if (saved.indexOf(opened) >= saved.indexOf(id)) close()
                    feedback.longPress()
                    state.lift(id, saved, down.position.y)
                    state.drag(start.position.y)
                    try {
                        while (true) {
                            // Before the rows and the scrolling parent, so neither acts on this finger too.
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.find { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) break
                            state.drag(change.position.y)
                        }
                    } finally {
                        place()
                    }
                }
            },
        verticalArrangement = Arrangement.spacedBy(Gap),
    ) {
        rows.forEachIndexed { index, id ->
            key(id) {
                val up = state.lifted == id
                ArrangeRow(
                    state = state,
                    id = id,
                    index = index,
                    open = open == id,
                    onOpen = { onOpen(id) },
                    focus = focus.takeIf { id == (open ?: rows.first()) },
                    label = { label(id) },
                    action = { action(id) },
                    options = { options(id) },
                    handle = {
                        Handle(
                            name(id),
                            "${index + 1} of ${rows.size}",
                            up,
                            onClick = {
                                if (up) {
                                    place()
                                } else if (byKey) {
                                    onClose()
                                    state.lift(id, ids)
                                }
                            },
                            onStep = { by ->
                                state.lift(id, ids)
                                state.move(by).also { place() }
                            },
                            modifier =
                                Modifier.onFocusChanged {
                                    if (!it.isFocused && state.lifted == id && !state.dragging) place()
                                },
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun ArrangeRow(
    state: Arranging,
    id: String,
    index: Int,
    open: Boolean,
    focus: FocusRequester?,
    onOpen: () -> Unit,
    handle: @Composable () -> Unit,
    label: @Composable () -> Unit,
    action: @Composable () -> Unit,
    options: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.large
    val up = state.lifted == id
    val lift by animateFloatAsState(if (up) 1f else 0f, PlayerTheme.effects(), label = "Lift")
    val fill by animateColorAsState(
        if (up) colors.surfaceContainerHighest else colors.surfaceContainerHigh,
        PlayerTheme.effects(),
        label = "Fill",
    )
    val target = if (focus == null) Modifier else Modifier.focusRequester(focus)
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(up, index) {
        if (!up || state.dragging) return@LaunchedEffect
        withFrameNanos { }
        // Keep the next place in view as well as this one.
        val height = state.heights[id]?.toFloat() ?: return@LaunchedEffect
        view.bringIntoView(Rect(0f, -height, 1f, height * 2))
    }
    // Follow the options as they grow, so none of them open out of sight.
    LaunchedEffect(open) { if (open) snapshotFlow { state.heights[id] }.collectLatest { view.bringIntoView() } }
    Column(
        Modifier
            .zIndex(if (state.raised == id) 1f else 0f)
            .bringIntoViewRequester(view)
            .onSizeChanged { state.heights[id] = it.height }
            .graphicsLayer {
                translationY = state.shift(id)
                scaleX = 1f + 0.015f * lift
                scaleY = scaleX
                shadowElevation = 12.dp.toPx() * lift
                this.shape = shape
            }.background(fill, shape),
    ) {
        Row(
            Modifier.fillMaxWidth().onSizeChanged { state.headers[id] = it.height },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            handle()
            ClickSurface(
                onClick = onOpen,
                modifier = target.weight(1f).heightIn(min = 64.dp),
                shape = clickShape(shape),
                colors =
                    clickColors(
                        Color.Transparent,
                        colors.onSurface,
                        colors.inverseSurface,
                        colors.inverseOnSurface,
                    ),
                scale = clickScale(FocusScale.ROW),
                glow = clickGlow(focusGlow()),
            ) {
                Bridged {
                    Box(
                        Modifier.align(Alignment.CenterStart).padding(horizontal = 8.dp, vertical = 10.dp),
                    ) { label() }
                }
            }
            action()
        }
        val enter = expandVertically(PlayerTheme.fastSpatial()) + fadeIn(PlayerTheme.effects())
        val exit = shrinkVertically(PlayerTheme.effects()) + fadeOut(PlayerTheme.effects())
        val motion = PlayerTheme.motionEnabled
        AnimatedVisibility(
            open,
            enter = if (motion) enter else EnterTransition.None,
            exit = if (motion) exit else ExitTransition.None,
        ) { Box(Modifier.padding(8.dp)) { options() } }
    }
}

@Composable
private fun Handle(
    name: String,
    place: String,
    up: Boolean,
    onClick: () -> Unit,
    onStep: (Int) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    ClickSurface(
        onClick = onClick,
        modifier =
            modifier.size(ButtonHeight).semantics {
                role = Role.Button
                contentDescription = "Move $name"
                // Android reads this out again each time the row changes places.
                stateDescription = if (up) "Moving, $place" else place
                customActions =
                    listOf(
                        CustomAccessibilityAction("Move up") { onStep(-1) },
                        CustomAccessibilityAction("Move down") { onStep(1) },
                    )
            },
        shape = clickShape(Pill),
        colors =
            clickColors(
                containerColor = Color.Transparent,
                contentColor = if (up) colors.primary else colors.onSurfaceVariant,
                focusedContainerColor = if (up) colors.primary else colors.inverseSurface,
                focusedContentColor = if (up) colors.onPrimary else colors.inverseOnSurface,
            ),
        scale = clickScale(FocusScale.BUTTON),
        glow = clickGlow(focusGlow()),
        // The list handles a finger, which drags rather than taps.
        takesTouch = false,
    ) {
        Bridged {
            Icon(if (up) PlayerIcons.UpDown else PlayerIcons.Handle, null, Modifier.align(Alignment.Center).size(24.dp))
        }
    }
}

/** Scrolls while a dragged row is held near the top or bottom, once the finger has moved that way. */
@Composable
private fun FollowEdges(
    state: Arranging,
    scroll: ScrollState,
) {
    val edge = with(LocalDensity.current) { 56.dp.toPx() }
    LaunchedEffect(state, state.dragging) {
        if (!state.dragging) return@LaunchedEffect

        fun finger() = state.listTop + state.finger - scroll.value
        val start = finger()
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val y = finger()
            val past = minOf(y - edge, 0f) + maxOf(y - (scroll.viewportSize - edge), 0f)
            if (past * (y - start) > 0) {
                val moved = scroll.scrollBy(past.coerceIn(-edge, edge) * (now - last) / 80_000_000f)
                if (moved != 0f) state.drag(state.finger + moved)
            }
            last = now
        }
    }
}

/** The finger, once it has rested on a row. Null if it left or moved first, which taps or scrolls instead. */
private suspend fun AwaitPointerEventScope.awaitHold(down: PointerInputChange): PointerInputChange? {
    var latest = down
    withTimeoutOrNull(HOLD_MS) {
        while (true) {
            val change = awaitPointerEvent().changes.find { it.id == down.id }
            val far = change != null && (change.position - down.position).getDistance() > viewConfiguration.touchSlop
            if (change == null || !change.pressed || far) return@withTimeoutOrNull
            latest = change
        }
    } ?: return latest
    return null
}

/** Where the rows are while one is off the list. All positions are pixels from the top of the list. */
private class Arranging(
    private val scope: CoroutineScope,
    private val gap: Float,
    private val spec: FiniteAnimationSpec<Float>?,
) {
    /** The row that is up, by finger or by remote. */
    var lifted by mutableStateOf<String?>(null)
        private set

    /** Drawn over its neighbours until another row lifts, so it lands on top of them. */
    var raised by mutableStateOf<String?>(null)
        private set
    var dragging by mutableStateOf(false)
        private set
    var finger by mutableFloatStateOf(0f)
        private set

    /** Where the list starts in the column that scrolls. */
    var listTop = 0f
    val heights = mutableStateMapOf<String, Int>()
    val headers = mutableMapOf<String, Int>()
    private var rows by mutableStateOf(emptyList<String>())
    private var grab = 0f
    private val shifts = mutableStateMapOf<String, Float>()
    private val slides = mutableMapOf<String, Job>()

    /** The saved order, or the one being tried out. A list that changed underneath wins. */
    fun shown(ids: List<String>) = if (lifted != null && rows.toSet() == ids.toSet()) rows else ids

    private fun top(id: String): Float =
        rows.takeWhile { it != id }.fold(0f) { y, row -> y + (heights[row] ?: 0) + gap }

    /** How far a row is drawn from its place. */
    fun shift(id: String): Float = if (dragging && id == lifted) finger - grab - top(id) else shifts[id] ?: 0f

    /** The row whose header is at [y]. Its options are not part of it. */
    fun rowAt(
        y: Float,
        ids: List<String>,
    ): String? {
        if (lifted == null) rows = ids
        return rows.find { y - top(it) in 0f..(headers[it] ?: 0).toFloat() }
    }

    fun lift(
        id: String,
        ids: List<String>,
        y: Float? = null,
    ) {
        rows = ids
        raised = id
        lifted = id
        if (y != null) {
            grab = y - top(id)
            finger = y
            dragging = true
        }
    }

    fun drag(y: Float) {
        val id = lifted ?: return
        finger = y
        while (true) {
            val at = rows.indexOf(id)
            val above = rows.getOrNull(at - 1)
            val below = rows.getOrNull(at + 1)
            val edge = y - grab
            if (above != null && edge < middle(above)) {
                move(-1)
            } else if (below != null && edge + (headers[id] ?: 0) > middle(below)) {
                move(1)
            } else {
                return
            }
        }
    }

    private fun middle(id: String) = top(id) + (heights[id] ?: 0) / 2f

    fun move(by: Int): Boolean {
        val id = lifted ?: return false
        val from = rows.indexOf(id)
        if (from + by !in rows.indices) return false
        slide { rows = rows.toMutableList().apply { add(from + by, removeAt(from)) } }
        return true
    }

    /** Puts the row down and returns the order. Null when no row was up. */
    fun place(): List<String>? {
        if (lifted == null) return null
        slide {
            lifted = null
            dragging = false
        }
        return rows
    }

    fun cancel(ids: List<String>) =
        slide {
            rows = ids
            lifted = null
            dragging = false
        }

    /** Applies [change], then lets every row travel from where it was drawn to its new place. */
    private fun slide(change: () -> Unit) {
        val before = rows.associateWith { top(it) + shift(it) }
        change()
        for (id in rows) {
            if (dragging && id == lifted) continue
            val from = (before[id] ?: continue) - top(id)
            if (from == (shifts[id] ?: 0f)) continue
            slides.remove(id)?.cancel()
            if (spec == null) continue
            shifts[id] = from
            slides[id] = scope.launch { animate(from, 0f, animationSpec = spec) { value, _ -> shifts[id] = value } }
        }
    }
}
