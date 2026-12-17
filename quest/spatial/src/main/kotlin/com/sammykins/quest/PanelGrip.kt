package com.sammykins.quest

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal const val BROWSE_DP_PER_METRE = 1250f
internal const val BROWSE_GRIP_DP = 64

@Composable
internal fun BrowseGrip(
    session: CinemaSession,
    edge: String,
) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        PanelGrip(
            "Move Browse from $edge",
            BROWSE_DP_PER_METRE,
            Modifier.fillMaxWidth(0.5f).height(BROWSE_GRIP_DP.dp),
        ) { session.browseOffset = it }
    }
}

@Composable
internal fun PanelGrip(
    label: String,
    dpPerMetre: Float,
    modifier: Modifier = Modifier,
    move: (Offset) -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val hovering by interactions.collectIsHoveredAsState()
    var dragging by remember { mutableStateOf(false) }
    val onMove by rememberUpdatedState(move)
    Box(
        modifier
            .semantics { contentDescription = label }
            .hoverable(interactions)
            .pointerInput(dpPerMetre) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    dragging = true
                    try {
                        while (true) {
                            val pointer = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!pointer.pressed) break
                            pointer.consume()
                            // The panel moves under the ray. Correct only part of the remaining error per frame.
                            val error = (pointer.position - down.position) / (density * dpPerMetre)
                            val distance = error.getDistance()
                            onMove(if (distance > 0.001f) error * minOf(0.45f, 0.025f / distance) else Offset.Zero)
                        }
                    } finally {
                        dragging = false
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val color =
            when {
                dragging -> Color(0xff98ceff)
                hovering -> Color.White
                else -> Color.LightGray
            }
        Box(
            Modifier
                .fillMaxWidth(if (dragging || hovering) 0.52f else 0.36f)
                .height(9.dp)
                .background(color, RoundedCornerShape(5.dp)),
        )
    }
}
