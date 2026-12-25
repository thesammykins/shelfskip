package com.sammykins.player.core.designsystem

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.slideInHorizontally
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MoreMenu(
    destinations: List<NavDestination>,
    selected: Int,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    val isTouch = touch()
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        if (isTouch && useBottomBar(maxWidth, maxHeight)) {
            ModalBottomSheet(
                onDismissRequest = onDismiss,
                sheetState =
                    rememberBottomSheetState(
                        initialValue = SheetValue.Hidden,
                        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
                    ),
            ) {
                MoreRows(destinations, selected, onSelect)
            }
        } else {
            val feedback = PlayerTheme.feedback
            val dismiss = {
                feedback.play(Cue.Back)
                onDismiss()
            }
            Dialog(
                onDismissRequest = dismiss,
                properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
            ) {
                FeedbackWindow {
                    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                        Box(Modifier.matchParentSize().pointerInput(onDismiss) { detectTapGestures { dismiss() } })
                        val visible = remember { MutableTransitionState(false).apply { targetState = true } }
                        AnimatedVisibility(
                            visibleState = visible,
                            modifier = Modifier.align(if (isTouch) Alignment.CenterStart else Alignment.CenterEnd),
                            enter = slideInHorizontally { if (isTouch) -it else it },
                        ) {
                            Panel(Modifier.width(380.dp).fillMaxHeight(), level = PanelLevel.High) {
                                MoreRows(destinations, selected, onSelect)
                            }
                        }
                    }
                }
            }
        }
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
