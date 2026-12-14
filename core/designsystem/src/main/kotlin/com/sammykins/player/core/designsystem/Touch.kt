@file:Suppress("ktlint:compose:compositionlocal-allowlist")

package com.sammykins.player.core.designsystem

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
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
internal fun showsFocus(): Boolean =
    LocalInput.current == Input.Remote || LocalInputModeManager.current.inputMode == InputMode.Keyboard

/** Whether system Back should behave as a touch-screen action rather than a TV remote action. */
@Composable
@ReadOnlyComposable
fun touch(): Boolean = LocalInput.current == Input.Touch

/** Expressive buttons square off a little while pressed. */
@Composable
@ReadOnlyComposable
internal fun pressedShape(): Shape = MaterialTheme.shapes.medium

@Composable
internal fun ClickSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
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
    Surface(
        onClick = click,
        modifier = if (takesTouch) modifier.touchInput(interactionSource, click, hold) else modifier,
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
    cue: Cue = Cue.Tap,
    shape: SelectableSurfaceShape = SelectableSurfaceDefaults.shape(),
    colors: SelectableSurfaceColors = SelectableSurfaceDefaults.colors(),
    scale: SelectableSurfaceScale = SelectableSurfaceDefaults.scale(),
    border: SelectableSurfaceBorder = SelectableSurfaceDefaults.border(),
    glow: SelectableSurfaceGlow = SelectableSurfaceDefaults.glow(),
    content: @Composable BoxScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val click = PlayerTheme.feedback.action(cue, onClick)
    Surface(
        selected = selected,
        onClick = click,
        modifier = modifier.touchInput(interaction, click, null),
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

/** Material's ripple, clipped by the surface it sits in. */
@Composable
internal fun BoxScope.TouchRipple(interaction: MutableInteractionSource) {
    if (touch()) Box(Modifier.matchParentSize().indication(interaction, ripple()))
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
    focusedContainerColor: Color,
    focusedContentColor: Color,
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
    focusedShape: Shape = shape,
    selectedShape: Shape = shape,
    focusedSelectedShape: Shape = shape,
    pressedSelectedShape: Shape = shape,
    pressedShape: Shape = shape,
): SelectableSurfaceShape {
    val focus = showsFocus()
    val touch = touch()
    return SelectableSurfaceDefaults.shape(
        shape = shape,
        focusedShape = if (focus) focusedShape else shape,
        pressedShape = if (touch) pressedShape else shape,
        selectedShape = selectedShape,
        focusedSelectedShape = if (focus) focusedSelectedShape else selectedShape,
        pressedSelectedShape = if (touch) pressedShape else pressedSelectedShape,
    )
}

@Composable
internal fun selectColors(
    containerColor: Color,
    contentColor: Color,
    focusedContainerColor: Color,
    focusedContentColor: Color,
    selectedContainerColor: Color,
    selectedContentColor: Color,
    focusedSelectedContainerColor: Color,
    focusedSelectedContentColor: Color,
): SelectableSurfaceColors {
    val focus = showsFocus()
    val touch = touch()
    return SelectableSurfaceDefaults.colors(
        containerColor = containerColor,
        contentColor = contentColor,
        focusedContainerColor = if (focus) focusedContainerColor else containerColor,
        focusedContentColor = if (focus) focusedContentColor else contentColor,
        pressedContainerColor = if (touch) containerColor else focusedContainerColor,
        pressedContentColor = if (touch) contentColor else focusedContentColor,
        selectedContainerColor = selectedContainerColor,
        selectedContentColor = selectedContentColor,
        focusedSelectedContainerColor = if (focus) focusedSelectedContainerColor else selectedContainerColor,
        focusedSelectedContentColor = if (focus) focusedSelectedContentColor else selectedContentColor,
        pressedSelectedContainerColor = if (touch) selectedContainerColor else focusedSelectedContainerColor,
        pressedSelectedContentColor = if (touch) selectedContentColor else focusedSelectedContentColor,
    )
}

@Composable
internal fun selectScale(focusedScale: Float): SelectableSurfaceScale =
    SelectableSurfaceDefaults.scale(focusedScale = if (focusLift()) focusedScale else 1f)

@Composable
internal fun selectGlow(focusedGlow: Glow): SelectableSurfaceGlow =
    SelectableSurfaceDefaults.glow(focusedGlow = if (showsFocus()) focusedGlow else Glow.None)

/** Shows [remote] under a D-pad and [touch] on a touch screen, for a piece that works differently by hand. */
@Composable
fun ByInput(
    remote: @Composable () -> Unit,
    touch: @Composable () -> Unit,
) {
    if (LocalInput.current == Input.Touch) touch() else remote()
}

/**
 * Room a scrolling row leaves at its ends for a focused card's lift and glow, so they aren't
 * clipped. A finger lifts nothing, so on a touch screen cards line up with the row's heading.
 */
val focusRoom: Dp
    @Composable
    @ReadOnlyComposable
    get() = if (showsFocus()) 12.dp else 0.dp
