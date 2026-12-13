package com.sammykins.player.shared

import android.view.Window
import androidx.compose.runtime.Composable
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect

/**
 * One owner per window, outside the individual episodes that overlap during navigation.
 * Resume also covers expanding from picture-in-picture. Headsets keep their system navigation.
 */
@Composable
internal fun PlaybackSystemBars(
    window: Window,
    immersive: Boolean,
) {
    LifecycleResumeEffect(window, immersive) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val before = controller.systemBarsBehavior
        val bars = if (immersive) WindowInsetsCompat.Type.systemBars() else WindowInsetsCompat.Type.statusBars()
        if (immersive) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        controller.hide(bars)
        onPauseOrDispose {
            controller.show(bars)
            if (immersive) controller.systemBarsBehavior = before
        }
    }
}
