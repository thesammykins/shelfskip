package com.sammykins.player.feature.player

import android.app.Activity
import android.media.AudioManager
import android.provider.Settings
import com.sammykins.player.core.designsystem.Level
import kotlin.math.roundToInt

/** The player window's own brightness, which goes with the window, and the device's media volume. */
internal class ScreenLevels(
    private val activity: Activity,
) {
    private val audio = activity.getSystemService(AudioManager::class.java)
    private val loudest = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    private var volume = 0f

    fun change(
        level: Level,
        by: Float,
    ): Float? =
        when (level) {
            Level.Brightness -> brighten(by)
            Level.Volume -> if (audio.isVolumeFixed) null else turnUp(by)
        }

    private fun brighten(by: Float): Float {
        val window = activity.window
        val current =
            window.attributes.screenBrightness.takeIf { it >= 0 }
                ?: (Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
        val next = (current.coerceAtMost(1f) + by).coerceIn(0.01f, 1f)
        window.attributes = window.attributes.apply { screenBrightness = next }
        return next
    }

    /** Volume has few steps, so keep the part of a step a slow drag has covered. */
    private fun turnUp(by: Float): Float {
        val step = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        if ((volume * loudest).roundToInt() != step) volume = step.toFloat() / loudest
        volume = (volume + by).coerceIn(0f, 1f)
        val next = (volume * loudest).roundToInt()
        if (next != step) audio.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
        return volume
    }
}
