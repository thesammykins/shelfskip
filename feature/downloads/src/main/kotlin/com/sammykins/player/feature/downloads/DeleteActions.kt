package com.sammykins.player.feature.downloads

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.DeleteButton
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.touch

/** One revealed action across both columns. A swipe can never confirm a deletion. */
internal class DeleteActions(
    private val ask: (Removal) -> Unit,
) {
    var revealed by mutableStateOf<String?>(null)

    fun close(): Boolean {
        val open = revealed != null
        revealed = null
        return open
    }

    @Composable
    fun Row(
        key: String,
        name: String,
        request: () -> Removal,
        modifier: Modifier = Modifier,
        /** Under a remote, the trash waits until its row has focus. */
        quiet: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val confirm = {
            close()
            ask(request())
        }
        val swipe = touch()
        val width = 64.dp
        var drag by remember(key) { mutableStateOf<Float?>(null) }
        val open = revealed == key
        val fraction by animateFloatAsState(
            drag ?: if (open) 1f else 0f,
            animationSpec = if (drag == null) tween(180) else snap(),
            label = "Trash reveal",
        )
        val gesture =
            if (!swipe) {
                Modifier
            } else {
                Modifier
                    .pointerInput(key) {
                        detectHorizontalDragGestures(
                            onDragStart = {
                                drag = if (revealed == key) 1f else 0f
                                if (revealed != key) close()
                            },
                            onHorizontalDrag = { _, delta ->
                                drag = ((drag ?: 0f) - delta / width.toPx()).coerceIn(0f, 1f)
                            },
                            onDragEnd = {
                                revealed = key.takeIf { (drag ?: 0f) >= 0.5f }
                                drag = null
                            },
                            onDragCancel = { drag = null },
                        )
                    }.semantics {
                        customActions =
                            listOf(
                                CustomAccessibilityAction("Delete $name") {
                                    confirm()
                                    true
                                },
                            )
                    }
            }
        var focused by remember(key) { mutableStateOf(false) }
        Row(
            modifier
                .onFocusChanged { focused = it.hasFocus }
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .then(gesture),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) { content() }
            if (!swipe) {
                AnimatedVisibility(
                    !quiet || focused,
                    enter = expandHorizontally() + fadeIn(),
                    exit = shrinkHorizontally() + fadeOut(),
                ) {
                    DeleteButton(name, null, confirm, Modifier.padding(start = 8.dp))
                }
            } else if (fraction > 0f) {
                Box(
                    Modifier
                        .width(
                            width * fraction,
                        ).clipToBounds()
                        .wrapContentWidth(Alignment.Start, unbounded = true)
                        .padding(start = 8.dp),
                ) {
                    DeleteButton(
                        name,
                        null,
                        confirm,
                        Modifier.background(PlayerTheme.colors.error.copy(alpha = 0.24f), CircleShape),
                    )
                }
            }
        }
    }
}
