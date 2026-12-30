@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package com.sammykins.player.core.designsystem

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.RippleDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceBorder
import androidx.tv.material3.ClickableSurfaceColors
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ClickableSurfaceGlow
import androidx.tv.material3.ClickableSurfaceScale
import androidx.tv.material3.ClickableSurfaceShape
import androidx.tv.material3.Glow
import androidx.tv.material3.SelectableSurfaceBorder
import androidx.tv.material3.SelectableSurfaceColors
import androidx.tv.material3.SelectableSurfaceDefaults
import androidx.tv.material3.SelectableSurfaceGlow
import androidx.tv.material3.SelectableSurfaceScale
import androidx.tv.material3.SelectableSurfaceShape
import androidx.tv.material3.Surface

/**
 * How the app is driven: a D-pad remote on a TV, or touch on a phone, tablet or foldable. `app`
 * resolves it once with [rememberInput] and passes it to [PlayerTheme]; features never read it.
 */
enum class Input { Remote, Touch }

internal val LocalInput = staticCompositionLocalOf { Input.Remote }

/** Remote on anything Android calls a TV, touch everywhere else. */
@Composable
fun rememberInput(): Input {
    val context = LocalContext.current
    return remember(context) { context.input() }
}

/** Android XR reports touch input, but the headset owns system navigation. */
@Composable
fun rememberHeadset(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        context.packageManager.hasSystemFeature("android.software.xr.api.spatial") ||
            context.packageManager.hasSystemFeature("android.software.xr.api.openxr")
    }
}

private fun Context.input(): Input {
    val tv =
        getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    return if (tv) Input.Remote else Input.Touch
}

/*
 * tv-material surfaces handle only keys and accessibility, never a finger. On a touch screen the
 * wrappers below add taps and long presses to the surface's own interaction source, so Material's
 * ripple plays and the surface takes its pressed shape. The TV focus treatment (near-white fill,
 * glow, lift) shows on a touch device only while a keyboard is driving it, as Android's focus does.
 * Under a remote every style is exactly what the component passes.
 */

/** Whether focus is drawn: always under a remote, and on a touch device only after a key press. */
@Composable
@ReadOnlyComposable
fun showsFocus(): Boolean =
    LocalInput.current == Input.Remote || LocalInputModeManager.current.inputMode == InputMode.Keyboard

/** Whether system Back should behave as a touch-screen action rather than a TV remote action. */
@Composable
@ReadOnlyComposable
fun touch(): Boolean = LocalInput.current == Input.Touch

/**
 * True on a headset, whose system gives a page no way back. A phone or tablet has Android's own Back, so its pages
 * show no button for it.
 */
internal val LocalBackButton = staticCompositionLocalOf { false }

/** Whether a page draws its own Back button. */
@Composable
@ReadOnlyComposable
fun showsBack(): Boolean = !touch() || LocalBackButton.current

@Composable
internal fun ClickSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    /** What a screen reader says holding does. */
    holdLabel: String = "More actions",
    cue: Cue = Cue.Tap,
    shape: ClickableSurfaceShape = ClickableSurfaceDefaults.shape(),
    colors: ClickableSurfaceColors = ClickableSurfaceDefaults.colors(),
    scale: ClickableSurfaceScale = ClickableSurfaceDefaults.scale(),
    border: ClickableSurfaceBorder = ClickableSurfaceDefaults.border(),
    glow: ClickableSurfaceGlow = ClickableSurfaceDefaults.glow(),
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    takesTouch: Boolean = true,
    content: @Composable BoxScope.() -> Unit,
) {
    val feedback = PlayerTheme.feedback
    val click = feedback.action(cue, onClick)
    val hold =
        onLongClick?.let { action ->
            {
                feedback.longPress()
                action()
            }
        }
    val named = if (hold == null) modifier else modifier.semantics { onLongClick(holdLabel, null) }
    Surface(
        onClick = click,
        modifier = if (takesTouch) named.touchInput(interactionSource, click, hold) else named,
        onLongClick = hold,
        shape = shape,
        colors = colors,
        scale = scale,
        border = border,
        glow = glow,
        interactionSource = interactionSource,
    ) {
        TouchRipple(interactionSource)
        content()
    }
}

@Composable
internal fun SelectSurface(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    cue: Cue = Cue.Tap,
    shape: SelectableSurfaceShape = SelectableSurfaceDefaults.shape(),
    colors: SelectableSurfaceColors = SelectableSurfaceDefaults.colors(),
    scale: SelectableSurfaceScale = SelectableSurfaceDefaults.scale(),
    border: SelectableSurfaceBorder = SelectableSurfaceDefaults.border(),
    glow: SelectableSurfaceGlow = SelectableSurfaceDefaults.glow(),
    content: @Composable BoxScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val feedback = PlayerTheme.feedback
    val click = feedback.action(cue, onClick)
    val hold =
        onLongClick?.let { action ->
            {
                feedback.longPress()
                action()
            }
        }
    val named = if (hold == null) modifier else modifier.semantics { onLongClick("More actions", null) }
    Surface(
        selected = selected,
        onClick = click,
        modifier = named.touchInput(interaction, click, hold),
        onLongClick = hold,
        shape = shape,
        colors = colors,
        scale = scale,
        border = border,
        glow = glow,
        interactionSource = interaction,
    ) {
        TouchRipple(interaction)
        content()
    }
}

private val KeyEvent.isOk get() = key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter

/**
 * Ignores OK until it goes down in this window. A menu opened by holding OK takes focus before the release, and a
 * `tv-material` surface clicks on any release it gets.
 */
@Composable
internal fun Modifier.freshPresses(): Modifier {
    val pressed = remember { booleanArrayOf(false) }
    return onPreviewKeyEvent {
        if (!it.isOk) return@onPreviewKeyEvent false
        if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) pressed[0] = true
        !pressed[0]
    }
}

/** Taps and long presses on a touch screen, reported to [interaction] as presses. Nothing under a remote. */
@Composable
internal fun Modifier.touchInput(
    interaction: MutableInteractionSource,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
): Modifier {
    if (!touch()) return this
    val click by rememberUpdatedState(onClick)
    val longClick by rememberUpdatedState(onLongClick)
    val hasLongClick = onLongClick != null
    return pointerInput(interaction, hasLongClick) {
        detectTapGestures(
            onPress = { offset ->
                val press = PressInteraction.Press(offset)
                interaction.emit(press)
                val released = tryAwaitRelease()
                interaction.emit(if (released) PressInteraction.Release(press) else PressInteraction.Cancel(press))
            },
            onLongPress = if (hasLongClick) ({ longClick?.invoke() }) else null,
            onTap = { click() },
        )
    }
}

/** A picture whose buttons sit on top of it answers a finger's hold too. The buttons say so to a screen reader. */
@Composable
fun Modifier.holdable(onHold: (() -> Unit)?): Modifier {
    if (onHold == null || !touch()) return this
    val feedback = PlayerTheme.feedback
    val hold by rememberUpdatedState(onHold)
    return pointerInput(Unit) {
        detectTapGestures(
            onLongPress = {
                feedback.longPress()
                hold()
            },
        )
    }
}

/** Holding a Material control that only knows taps. It sees the finger first, so the tap doesn't follow the hold. */
@Composable
internal fun Modifier.holdFirst(onHold: (() -> Unit)?): Modifier {
    if (onHold == null) return this
    val feedback = PlayerTheme.feedback
    val hold by rememberUpdatedState {
        feedback.longPress()
        onHold()
    }
    return semantics {
        onLongClick("More actions") {
            hold()
            true
        }
    }.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            try {
                withTimeout(
                    viewConfiguration.longPressTimeoutMillis,
                ) { waitForUpOrCancellation(PointerEventPass.Initial) }
            } catch (_: PointerEventTimeoutCancellationException) {
                hold()
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
    }
}

/**
 * Material's ripple, clipped by the surface it sits in. Code can focus a control that a finger pressed, such as a
 * menu's button when the menu closes, and that must not leave a fill behind.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BoxScope.TouchRipple(interaction: MutableInteractionSource) {
    if (!touch()) return
    val focus = showsFocus()
    val config = if (focus) LocalRippleConfiguration.current else RippleConfiguration(rippleAlpha = Unfocused)
    CompositionLocalProvider(LocalRippleConfiguration provides config) {
        // A ripple keeps the fill it drew for focus, even after a finger takes over from a keyboard.
        key(focus) { Box(Modifier.matchParentSize().indication(interaction, ripple())) }
    }
}

// Material's own values, but for focus.
private val Unfocused =
    RippleDefaults.RippleAlpha.run {
        RippleAlpha(
            draggedAlpha = draggedAlpha,
            focusedAlpha = 0f,
            hoveredAlpha = hoveredAlpha,
            pressedAlpha = pressedAlpha,
        )
    }

/*
 * Styles. Each takes what the component draws under a remote and returns it unchanged there. On a
 * touch screen focus looks like rest unless a keyboard is in use, and a press keeps the rest colours
 * so the ripple carries it.
 */

@Composable
internal fun clickShape(
    shape: Shape,
    focusedShape: Shape = shape,
    pressedShape: Shape = shape,
): ClickableSurfaceShape {
    val focus = showsFocus()
    return ClickableSurfaceDefaults.shape(
        shape = shape,
        focusedShape = if (focus) focusedShape else shape,
        pressedShape = if (touch()) pressedShape else shape,
    )
}

@Composable
internal fun clickColors(
    containerColor: Color,
    contentColor: Color,
    focusedContainerColor: Color = MaterialTheme.colorScheme.inverseSurface,
    focusedContentColor: Color = MaterialTheme.colorScheme.inverseOnSurface,
): ClickableSurfaceColors {
    val focus = showsFocus()
    val touch = touch()
    return ClickableSurfaceDefaults.colors(
        containerColor = containerColor,
        contentColor = contentColor,
        focusedContainerColor = if (focus) focusedContainerColor else containerColor,
        focusedContentColor = if (focus) focusedContentColor else contentColor,
        pressedContainerColor = if (touch) containerColor else focusedContainerColor,
        pressedContentColor = if (touch) contentColor else focusedContentColor,
    )
}

@Composable
internal fun clickScale(focusedScale: Float): ClickableSurfaceScale =
    ClickableSurfaceDefaults.scale(focusedScale = if (focusLift()) focusedScale else 1f)

@Composable
private fun focusLift() = showsFocus() && LocalDisplayProfile.current != DisplayProfile.Glasses

@Composable
internal fun clickGlow(focusedGlow: Glow): ClickableSurfaceGlow =
    ClickableSurfaceDefaults.glow(focusedGlow = if (showsFocus()) focusedGlow else Glow.None)

@Composable
internal fun clickBorder(focusedBorder: Border): ClickableSurfaceBorder =
    ClickableSurfaceDefaults.border(focusedBorder = if (showsFocus()) focusedBorder else Border.None)

@Composable
internal fun selectShape(
    shape: Shape,
    activeShape: Shape = shape,
): SelectableSurfaceShape {
    val focus = showsFocus()
    val touch = touch()
    return SelectableSurfaceDefaults.shape(
        shape = shape,
        focusedShape = if (focus) activeShape else shape,
        pressedShape = if (touch) activeShape else shape,
        selectedShape = activeShape,
        focusedSelectedShape = activeShape,
        pressedSelectedShape = activeShape,
    )
}

@Composable
internal fun selectColors(
    containerColor: Color,
    contentColor: Color,
    selectedContentColor: Color,
): SelectableSurfaceColors {
    val scheme = MaterialTheme.colorScheme
    val focus = showsFocus()
    val touch = touch()
    return SelectableSurfaceDefaults.colors(
        containerColor = containerColor,
        contentColor = contentColor,
        focusedContainerColor = if (focus) scheme.inverseSurface else containerColor,
        focusedContentColor = if (focus) scheme.inverseOnSurface else contentColor,
        pressedContainerColor = if (touch) containerColor else scheme.inverseSurface,
        pressedContentColor = if (touch) contentColor else scheme.inverseOnSurface,
        selectedContainerColor = scheme.secondaryContainer,
        selectedContentColor = selectedContentColor,
        focusedSelectedContainerColor = if (focus) scheme.inverseSurface else scheme.secondaryContainer,
        focusedSelectedContentColor = if (focus) scheme.inverseOnSurface else selectedContentColor,
        pressedSelectedContainerColor = if (touch) scheme.secondaryContainer else scheme.inverseSurface,
        pressedSelectedContentColor = if (touch) selectedContentColor else scheme.inverseOnSurface,
    )
}

@Composable
internal fun selectScale(focusedScale: Float): SelectableSurfaceScale =
    SelectableSurfaceDefaults.scale(focusedScale = if (focusLift()) focusedScale else 1f)

@Composable
internal fun selectGlow(focusedGlow: Glow): SelectableSurfaceGlow =
    SelectableSurfaceDefaults.glow(focusedGlow = if (showsFocus()) focusedGlow else Glow.None)

/**
 * Room a scrolling row leaves at its ends for a focused card's lift and glow, so they aren't
 * clipped. A finger lifts nothing, so on a touch screen cards line up with the row's heading.
 */
val focusRoom: Dp
    @Composable
    @ReadOnlyComposable
    get() = if (showsFocus()) 12.dp else 0.dp
