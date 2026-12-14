package com.sammykins.player.feature.player

import android.content.Context
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sammykins.player.core.designsystem.BackSwipe
import com.sammykins.player.core.designsystem.PlaybackBackHint
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.dockPinned
import kotlinx.coroutines.delay
import kotlin.time.TimeSource

/** Belongs to one playback session. Only the fact that we've explained Back survives it. */
internal class MobileBack {
    private class Hint(
        val swipe: BackSwipe?,
        val first: Boolean,
        val duration: Long,
    ) {
        private val start = TimeSource.Monotonic.markNow()
        val remaining get() = duration - start.elapsedNow().inWholeMilliseconds
    }

    private var hint by mutableStateOf<Hint?>(null)

    fun cancel() {
        hint = null
    }

    @Composable
    fun Handle(
        enabled: Boolean,
        hideControls: () -> Unit,
        exit: () -> Unit,
    ) {
        val context = LocalContext.current
        val accessibility = LocalAccessibilityManager.current
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val active by rememberUpdatedState(enabled)
        LifecycleResumeEffect(enabled) { onPauseOrDispose { cancel() } }
        PredictiveBackHandler(enabled) { progress ->
            // A cancelled gesture throws out of collect. A button completes with no swipe events.
            var start: BackEventCompat? = null
            progress.collect { if (start == null) start = it }
            if (!active || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@PredictiveBackHandler
            if ((hint?.remaining ?: 0) > 0) {
                cancel()
                exit()
                return@PredictiveBackHandler
            }
            val swipe =
                start?.let {
                    when (it.swipeEdge) {
                        BackEventCompat.EDGE_LEFT -> BackSwipe(true, it.touchY)
                        BackEventCompat.EDGE_RIGHT -> BackSwipe(false, it.touchY)
                        else -> null
                    }
                }
            val prefs = context.getSharedPreferences("playback-hints", Context.MODE_PRIVATE)
            val first = !prefs.getBoolean("back", false)
            if (first) prefs.edit { putBoolean("back", true) }
            val duration =
                accessibility?.calculateRecommendedTimeoutMillis(
                    3000L,
                    containsIcons = true,
                    containsText = true,
                    containsControls = false,
                ) ?: 3000L
            hideControls()
            hint = Hint(swipe, first, duration)
        }
        val current = hint
        LaunchedEffect(current) {
            if (current == null) return@LaunchedEffect
            delay(current.remaining)
            if (hint === current) cancel()
        }
    }

    @Composable
    fun Overlay(
        locked: Boolean,
        modifier: Modifier = Modifier,
    ) {
        val effects = PlayerTheme.effects<Float>()
        val spring = PlayerTheme.fastSpatial<Float>()
        // The unlock button and tabletop controls stay over the film even with the dock hidden.
        val inset = if (locked || dockPinned()) 56.dp else 0.dp
        AnimatedContent(
            targetState = hint,
            modifier = modifier.padding(top = inset),
            transitionSpec = {
                (fadeIn(effects) + scaleIn(spring, initialScale = 0.97f) togetherWith fadeOut(effects)).using(null)
            },
            label = "back hint",
        ) { shown ->
            if (shown == null) return@AnimatedContent
            var fraction by remember(shown) { mutableFloatStateOf(1f) }
            val motion = PlayerTheme.motionEnabled
            LaunchedEffect(shown, motion) {
                if (motion) {
                    while (shown.remaining > 0) {
                        withFrameNanos { fraction = (shown.remaining.toFloat() / shown.duration).coerceAtLeast(0f) }
                    }
                }
            }
            PlaybackBackHint(shown.swipe, shown.first, { fraction })
        }
    }
}
