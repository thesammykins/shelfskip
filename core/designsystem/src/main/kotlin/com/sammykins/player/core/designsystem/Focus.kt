package com.sammykins.player.core.designsystem

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Glow
import androidx.tv.material3.SelectableSurfaceDefaults
import androidx.tv.material3.LocalContentColor as TvLocalContentColor

/*
 * Compose Material 3's Button, FilterChip and ToggleButton show only a faint state layer under
 * D-pad focus, so everything that takes focus is built on tv-material surfaces to Material's
 * published shapes, with Google TV's focus: a near-white fill, a glow from the poster's scheme, a
 * lift by the standard steps and a shape change.
 */

internal object FocusScale {
    const val ROW = 1.025f
    const val BUTTON = 1.05f
    const val CARD = 1.1f
}

internal val Pill = RoundedCornerShape(percent = 50)
private val ButtonHeight = 48.dp

/** Inline with the title facts until focused or pressed. Keep the full button hit area. */
@Composable
fun RatingButton(
    action: ButtonAction,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val focused = showsFocus()
    ClickSurface(
        onClick = action.onClick,
        onLongClick = action.onLongClick,
        cue = action.cue,
        modifier = modifier.heightIn(min = ButtonHeight).widthIn(min = ButtonHeight),
        shape = clickShape(Pill),
        colors =
            ClickableSurfaceDefaults.colors(
                containerColor = Color.Transparent,
                contentColor = colors.onSurfaceVariant,
                focusedContainerColor = if (focused) colors.inverseSurface else Color.Transparent,
                focusedContentColor = if (focused) colors.inverseOnSurface else colors.onSurfaceVariant,
                pressedContainerColor = colors.inverseSurface,
                pressedContentColor = colors.inverseOnSurface,
            ),
        scale = clickScale(FocusScale.BUTTON),
        glow = clickGlow(focusGlow()),
    ) {
        Bridged {
            Row(
                Modifier.align(Alignment.Center).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                action.icon?.let { Icon(it, contentDescription = null, Modifier.size(22.dp)) }
                PlayerText(action.label, style = PlayerTheme.type.label, maxLines = 1)
            }
        }
    }
}

/** An icon-only button in a group: a little wider than tall, so its round end reads as the group's end. */
private val IconButtonWidth = 56.dp

@Composable
@ReadOnlyComposable
internal fun focusGlow() =
    Glow(elevationColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f), elevation = 12.dp)

@Composable
@ReadOnlyComposable
private fun focusBorder(shape: Shape) =
    Border(BorderStroke(3.dp, MaterialTheme.colorScheme.inverseSurface), inset = 0.dp, shape = shape)

/** tv-material surfaces set their own content colour; pass it to the Material text and icons inside. */
@Composable
internal fun BoxScope.Bridged(content: @Composable BoxScope.() -> Unit) {
    CompositionLocalProvider(LocalContentColor provides TvLocalContentColor.current) { content() }
}

@Composable
fun PlayerIcon(
    image: ImageVector,
    description: String?,
    modifier: Modifier = Modifier,
) {
    Icon(image, description, modifier)
}

/**
 * One action in a [ButtonGroup]. The first primary action is filled with the poster's primary colour.
 * An [iconOnly] action shows just its icon and names itself by [label] to accessibility; while
 * [progress] is set, a ring around the icon fills to it, such as a download in flight.
 */
@Immutable
class ButtonAction(
    val label: String,
    val onClick: () -> Unit,
    val icon: ImageVector? = null,
    val primary: Boolean = false,
    val onLongClick: (() -> Unit)? = null,
    val iconOnly: Boolean = false,
    val progress: Float? = null,
    val cue: Cue = Cue.Tap,
    val revealLabelOnFocus: Boolean = false,
)

/**
 * Material's connected button group: 2 dp gaps, fully round outer ends and small inner corners.
 * The focused button becomes a filled pill. A revealing label moves its neighbours rather than covering them.
 */
@Composable
fun ButtonGroup(
    actions: List<ButtonAction>,
    modifier: Modifier = Modifier,
    actionModifier: (Int) -> Modifier = { Modifier },
) {
    // Scrollable rows also bring focused actions into view on TV at larger font scales.
    val room = focusRoom
    Row(
        modifier.bleed(room).actionScroll().padding(horizontal = room),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        actions.forEachIndexed { index, action ->
            val shape =
                when {
                    actions.size == 1 -> Pill
                    index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShape
                    index == actions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShape
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes().shape
                }
            PlayerButton(
                action = action,
                shape = shape,
                focusedScale = 1f,
                modifier = actionModifier(index),
            )
        }
    }
}

/** A single button, the same as one in a [ButtonGroup]. */
@Composable
fun PlayerButton(
    action: ButtonAction,
    modifier: Modifier = Modifier,
) {
    PlayerButton(action = action, shape = Pill, focusedScale = FocusScale.BUTTON, modifier = modifier)
}

@Composable
private fun PlayerButton(
    action: ButtonAction,
    shape: Shape,
    focusedScale: Float,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val interactions = remember { MutableInteractionSource() }
    val size =
        if (action.iconOnly) {
            modifier
                .size(
                    IconButtonWidth,
                    ButtonHeight,
                ).semantics { contentDescription = action.label }
        } else {
            modifier.heightIn(min = ButtonHeight)
        }
    ClickSurface(
        onClick = action.onClick,
        onLongClick = action.onLongClick,
        cue = action.cue,
        interactionSource = interactions,
        modifier = size,
        shape = clickShape(shape = shape, focusedShape = Pill, pressedShape = pressedShape()),
        colors =
            clickColors(
                containerColor = if (action.primary) colors.primary else colors.secondaryContainer,
                contentColor = if (action.primary) colors.onPrimary else colors.onSecondaryContainer,
                focusedContainerColor = colors.inverseSurface,
                focusedContentColor = colors.inverseOnSurface,
            ),
        scale = clickScale(focusedScale = focusedScale),
        glow = clickGlow(focusedGlow = focusGlow()),
    ) {
        Bridged {
            if (action.revealLabelOnFocus) {
                val focused = interactions.collectIsFocusedAsState().value
                RevealingLabel(requireNotNull(action.icon), action.label, focused, Modifier.align(Alignment.Center))
            } else if (action.iconOnly) {
                Box(Modifier.align(Alignment.Center), contentAlignment = Alignment.Center) {
                    action.progress?.let {
                        val stroke = Stroke(with(LocalDensity.current) { 2.5.dp.toPx() }, cap = StrokeCap.Round)
                        CircularWavyProgressIndicator(
                            progress = { it },
                            modifier = Modifier.size(38.dp),
                            color = LocalContentColor.current,
                            trackColor = LocalContentColor.current.copy(alpha = 0.24f),
                            stroke = stroke,
                            trackStroke = stroke,
                            wavelength = 12.dp,
                            waveSpeed = if (LocalMotion.current) 12.dp else 0.dp,
                        )
                    }
                    action.icon?.let {
                        Icon(
                            it,
                            contentDescription = null,
                            Modifier.size(if (action.progress == null) 22.dp else 18.dp),
                        )
                    }
                }
            } else {
                Row(
                    Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    action.icon?.let { Icon(it, contentDescription = null, Modifier.size(20.dp)) }
                    // A finger has no focus to scroll a long label into view, so one that doesn't fit scrolls by itself.
                    PlayerText(action.label, style = PlayerTheme.type.label, maxLines = 1, marquee = touch())
                }
            }
        }
    }
}

/** Material's Expressive filter chip: 12 dp corners that become a full pill when on. */
@Composable
fun FilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 16.dp,
    cue: Cue = Cue.Tap,
) {
    val colors = MaterialTheme.colorScheme
    val square = RoundedCornerShape(12.dp)
    SelectSurface(
        selected = selected,
        onClick = onClick,
        cue = cue,
        modifier = modifier.heightIn(min = if (touch()) ButtonHeight else 40.dp).widthIn(min = ButtonHeight),
        shape =
            selectShape(
                shape = square,
                focusedShape = Pill,
                selectedShape = Pill,
                focusedSelectedShape = Pill,
                pressedSelectedShape = Pill,
                pressedShape = Pill,
            ),
        colors =
            selectColors(
                containerColor = colors.surfaceContainerHigh,
                contentColor = colors.onSurfaceVariant,
                focusedContainerColor = colors.inverseSurface,
                focusedContentColor = colors.inverseOnSurface,
                selectedContainerColor = colors.secondaryContainer,
                selectedContentColor = colors.onSecondaryContainer,
                focusedSelectedContainerColor = colors.inverseSurface,
                focusedSelectedContentColor = colors.inverseOnSurface,
            ),
        scale = selectScale(focusedScale = FocusScale.BUTTON),
        border =
            SelectableSurfaceDefaults.border(
                border = Border(BorderStroke(1.dp, colors.outlineVariant), shape = square),
                focusedBorder = Border.None,
                selectedBorder = Border.None,
                focusedSelectedBorder = Border.None,
            ),
        glow = selectGlow(focusedGlow = focusGlow()),
    ) {
        Bridged {
            Row(
                Modifier.align(Alignment.Center).padding(horizontal = horizontalPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (selected) Icon(PlayerIcons.Check, contentDescription = null, Modifier.size(18.dp))
                PlayerText(label, style = PlayerTheme.type.label, maxLines = 1)
            }
        }
    }
}

/** The player's Play toggle: round while paused, a rounded square while playing, as Material's toggle button. */
@Composable
fun PlayToggle(
    playing: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val square = MaterialTheme.shapes.large
    SelectSurface(
        selected = playing,
        onClick = onToggle,
        modifier = modifier.size(64.dp),
        shape =
            selectShape(
                shape = Pill,
                selectedShape = square,
                focusedSelectedShape = square,
                pressedSelectedShape = square,
            ),
        colors =
            selectColors(
                containerColor = colors.primary,
                contentColor = colors.onPrimary,
                focusedContainerColor = colors.inverseSurface,
                focusedContentColor = colors.inverseOnSurface,
                selectedContainerColor = colors.primary,
                selectedContentColor = colors.onPrimary,
                focusedSelectedContainerColor = colors.inverseSurface,
                focusedSelectedContentColor = colors.inverseOnSurface,
            ),
        scale = selectScale(focusedScale = FocusScale.BUTTON),
        glow = selectGlow(focusedGlow = focusGlow()),
    ) {
        Bridged {
            Icon(
                if (playing) PlayerIcons.Pause else PlayerIcons.Play,
                contentDescription = if (playing) "Pause" else "Play",
                modifier = Modifier.align(Alignment.Center).size(32.dp),
            )
        }
    }
}

/**
 * A poster or still. It lifts by 1.1, gains an edge and a glow, and its corners grow on focus.
 * Holding OK runs [onLongClick] instead of [onClick].
 */
@Composable
fun MediaCard(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    aspectRatio: Float = 2f / 3f,
    onLongClick: (() -> Unit)? = null,
    shape: Shape? = null,
    cue: Cue = Cue.Open,
    image: @Composable () -> Unit,
) {
    val shapes = MaterialTheme.shapes
    val focused = shape ?: shapes.largeIncreased
    ClickSurface(
        onClick = onClick,
        onLongClick = onLongClick,
        cue = cue,
        modifier = modifier.aspectRatio(aspectRatio),
        shape = clickShape(shape = shape ?: shapes.medium, focusedShape = focused),
        colors =
            ClickableSurfaceDefaults.colors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
        scale = clickScale(focusedScale = FocusScale.CARD),
        border = clickBorder(focusedBorder = focusBorder(focused)),
        glow = clickGlow(focusedGlow = focusGlow()),
    ) { image() }
}

/**
 * A wide row, such as an episode or a setting. It fills near-white and lifts by 1.025 on focus.
 * Holding it runs [onLongClick] instead of [onClick].
 */
@Composable
fun WideRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    verticalPadding: Dp = 14.dp,
    cue: Cue = Cue.Tap,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    ClickSurface(
        onClick = onClick,
        onLongClick = onLongClick,
        cue = cue,
        modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(shape = MaterialTheme.shapes.large),
        colors =
            clickColors(
                containerColor = colors.surfaceContainer,
                contentColor = colors.onSurface,
                focusedContainerColor = colors.inverseSurface,
                focusedContentColor = colors.inverseOnSurface,
            ),
        scale = clickScale(focusedScale = FocusScale.ROW),
        glow = clickGlow(focusedGlow = focusGlow()),
    ) { Bridged { Box(Modifier.padding(horizontal = 20.dp, vertical = verticalPadding)) { content() } } }
}

@Composable
fun ViewerButton(
    name: String,
    requiresPin: Boolean,
    index: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    ClickSurface(
        onClick = onClick,
        cue = Cue.Open,
        modifier = modifier,
        shape = clickShape(MaterialTheme.shapes.extraLarge),
        colors = clickColors(Color.Transparent, colors.onSurface, colors.inverseSurface, colors.inverseOnSurface),
        scale = clickScale(FocusScale.BUTTON),
        glow = clickGlow(focusGlow()),
    ) {
        Bridged {
            Column(
                Modifier.align(Alignment.Center).padding(horizontal = 8.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Avatar(name.take(1), size = 76.dp, variant = index)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    PlayerText(name, Modifier.weight(1f, fill = false), style = PlayerTheme.type.title, maxLines = 2)
                    if (requiresPin) Icon(PlayerIcons.LockTouch, "PIN required", Modifier.size(16.dp))
                }
            }
        }
    }
}

/** One focus target for the whole row. The switch itself only reflects the stored value. */
@Composable
fun ToggleRow(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    WideRow(
        onClick,
        modifier.semantics {
            role = Role.Switch
            toggleableState = ToggleableState(enabled)
        },
        verticalPadding = if (touch()) 10.dp else 4.dp,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PlayerText(label, Modifier.weight(1f), style = PlayerTheme.type.bodyLarge)
            Switch(checked = enabled, onCheckedChange = null)
        }
    }
}

/** The trash icon opens a dialog. Only that dialog gets a destructive [armedLabel]. */
@Composable
fun DeleteButton(
    title: String,
    armedLabel: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val armed = armedLabel != null
    val shape = if (armed) MaterialTheme.shapes.large else Pill
    ClickSurface(
        onClick = onClick,
        cue = if (armed) Cue.Tap else Cue.Open,
        modifier =
            modifier.heightIn(min = ButtonHeight).widthIn(min = ButtonHeight).semantics {
                contentDescription = if (armed) "Confirm delete $title, $armedLabel" else "Delete $title"
            },
        shape = ClickableSurfaceDefaults.shape(shape = shape, focusedShape = shape),
        colors =
            clickColors(
                containerColor = if (armed) colors.errorContainer else Color.Transparent,
                contentColor = if (armed) colors.onErrorContainer else colors.onSurfaceVariant,
                focusedContainerColor = if (armed) colors.error else colors.inverseSurface,
                focusedContentColor = if (armed) colors.onError else colors.inverseOnSurface,
            ),
        scale = clickScale(focusedScale = FocusScale.BUTTON),
        glow = clickGlow(focusedGlow = focusGlow()),
    ) {
        Bridged {
            Row(
                Modifier.align(Alignment.Center).padding(horizontal = if (armed && !touch()) 20.dp else 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!armed || !touch()) Icon(PlayerIcons.Delete, contentDescription = null, Modifier.size(22.dp))
                if (armedLabel != null) PlayerText(armedLabel, style = PlayerTheme.type.label)
            }
        }
    }
}

@Composable
private fun RevealingLabel(
    icon: ImageVector,
    label: String,
    focused: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(IconButtonWidth, ButtonHeight), contentAlignment = Alignment.Center) {
            Icon(icon, if (focused) null else label, Modifier.size(if (focused) 26.dp else 22.dp))
        }
        AnimatedVisibility(
            visible = focused,
            enter = expandHorizontally(tween(180), Alignment.Start) + fadeIn(tween(180)),
            exit = shrinkHorizontally(tween(180), Alignment.Start) + fadeOut(tween(120)),
        ) {
            PlayerText(label, Modifier.padding(end = 24.dp), style = PlayerTheme.type.label, maxLines = 1)
        }
    }
}

/** One destination in the navigation. */
@Immutable
class NavDestination(
    val label: String,
    val icon: ImageVector,
    val revealLabelOnFocus: Boolean = false,
) {
    internal val iconOnly get() = icon == PlayerIcons.Settings
}

/** A navigation item: icon beside its label when [labelled], otherwise a round icon button. */
@Composable
fun NavItem(
    destination: NavDestination,
    selected: Boolean,
    onClick: () -> Unit,
    labelled: Boolean,
    modifier: Modifier = Modifier,
    focused: Boolean = false,
) {
    val reveal = destination.revealLabelOnFocus && LocalLayout.current == Layout.Backdrop
    val colors = MaterialTheme.colorScheme
    SelectSurface(
        selected = selected,
        onClick = onClick,
        cue = Cue.Open,
        modifier = if (labelled || reveal) modifier.heightIn(min = ButtonHeight) else modifier.size(ButtonHeight),
        shape = SelectableSurfaceDefaults.shape(shape = Pill),
        colors =
            selectColors(
                containerColor = colors.surfaceContainer.copy(alpha = 0f),
                contentColor = colors.onSurfaceVariant,
                focusedContainerColor = colors.inverseSurface,
                focusedContentColor = colors.inverseOnSurface,
                selectedContainerColor = colors.secondaryContainer,
                selectedContentColor = colors.onSecondaryContainer,
                focusedSelectedContainerColor = colors.inverseSurface,
                focusedSelectedContentColor = colors.inverseOnSurface,
            ),
        scale = selectScale(focusedScale = FocusScale.BUTTON),
        glow = selectGlow(focusedGlow = focusGlow()),
    ) {
        Bridged {
            if (reveal) {
                RevealingLabel(destination.icon, destination.label, focused, Modifier.align(Alignment.Center))
            } else if (labelled) {
                Row(
                    Modifier.align(Alignment.CenterStart).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(destination.icon, contentDescription = null, Modifier.size(22.dp))
                    PlayerText(destination.label, style = PlayerTheme.type.label)
                }
            } else {
                Icon(destination.icon, destination.label, Modifier.align(Alignment.Center).size(22.dp))
            }
        }
    }
}
