package com.sammykins.player.playback

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Surface
import android.view.Window
import kotlin.math.abs
import kotlin.math.roundToInt

private const val SWITCH_TIMEOUT_MS = 2_000L

/** A TV shows nothing for about this long after Android says the new rate is in use. */
private const val BLANK_MS = 1_000L

/**
 * Asks the screen for a film's own rate and calls [hold] while a TV goes blank to change, so the
 * opening isn't lost behind it. Android 12 and later follow the device's own setting for such
 * changes. Before that only the app can choose the mode, and only a TV gets one.
 */
internal class FilmRate(
    private val context: Context,
    private val hold: (Boolean) -> Unit,
) : DisplayManager.DisplayListener {
    private val displays = context.getSystemService(DisplayManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val done = Runnable { settle() }
    private var asked = 0f
    private var waitingFrom: Int? = null

    fun request(
        rate: Float,
        surface: Surface,
        display: Display?,
    ) {
        if (rate == asked || !surface.isValid || display == null) return
        asked = rate
        val mode = display.mode
        val target = if (rate > 0) mode.betterFor(rate, display.supportedModes.toList()) else null
        val switches =
            if (Build.VERSION.SDK_INT >= 31) {
                surface.setFrameRate(
                    rate,
                    Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    Surface.CHANGE_FRAME_RATE_ALWAYS,
                )
                displays.matchContentFrameRateUserPreference == DisplayManager.MATCH_CONTENT_FRAMERATE_ALWAYS &&
                    target != null && mode.alternativeRefreshRates.none { it.shows(rate) }
            } else {
                val window = context.window()
                val television = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
                if (window != null && television) prefer(window, target?.modeId ?: 0)
                window != null && television && target != null
            }
        if (switches) {
            waitingFrom = mode.modeId
            displays.registerDisplayListener(this, handler)
            handler.postDelayed(done, SWITCH_TIMEOUT_MS)
            hold(true)
        }
    }

    fun release() {
        settle()
        if (Build.VERSION.SDK_INT < 31) context.window()?.let { prefer(it, 0) }
    }

    private fun prefer(
        window: Window,
        mode: Int,
    ) {
        if (window.attributes.preferredDisplayModeId == mode) return
        window.attributes = window.attributes.apply { preferredDisplayModeId = mode }
    }

    private fun settle() {
        if (waitingFrom == null) return
        waitingFrom = null
        handler.removeCallbacks(done)
        displays.unregisterDisplayListener(this)
        hold(false)
    }

    override fun onDisplayChanged(id: Int) {
        val mode = displays.getDisplay(id)?.mode ?: return
        if (mode.modeId == waitingFrom || !mode.refreshRate.shows(asked)) return
        handler.removeCallbacks(done)
        handler.postDelayed(done, BLANK_MS)
    }

    override fun onDisplayAdded(id: Int) = Unit

    override fun onDisplayRemoved(id: Int) = Unit
}

/** The mode of this size that shows each frame equally long, or null when the current one does. Menus prefer a fast one. */
private fun Display.Mode.betterFor(
    rate: Float,
    modes: List<Display.Mode>,
): Display.Mode? {
    if (refreshRate.shows(rate)) return null
    return modes
        .filter {
            it.physicalWidth == physicalWidth && it.physicalHeight == physicalHeight && it.refreshRate.shows(rate)
        }.sortedBy { abs(it.refreshRate - rate * it.refreshRate.repeats(rate)) }
        .maxByOrNull { it.refreshRate.repeats(rate) }
}

private fun Float.repeats(rate: Float) = (this / rate).roundToInt()

/** 24 Hz counts for 23.976 fps: a frame repeats once in 40 seconds. */
private fun Float.shows(rate: Float): Boolean {
    val repeats = repeats(rate)
    return repeats >= 1 && abs(this - rate * repeats) <= this * 0.0011f
}

private fun Context.window(): Window? =
    when (this) {
        is Activity -> window
        is ContextWrapper -> baseContext.window()
        else -> null
    }
