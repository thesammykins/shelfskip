package com.sammykins.player.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/** One request per stretch of local playback. Android delivers both callbacks on the main thread. */
internal class PlaybackFocus(
    private val context: Context,
    private val setPlaying: (Boolean) -> Unit,
) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private var current: Request? = null
    var active = true

    fun play() {
        // A late cast return must not restart audio after an ordinary activity stop.
        if (!active) return
        val previous = current
        if (previous != null) {
            if (!previous.interrupted) setPlaying(true)
            return
        }
        val request = Request()
        if (manager.requestAudioFocus(request.focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            setPlaying(false)
            return
        }
        current = request
        // Keep listening through a call. Unplugging while already paused must cancel the return.
        context.registerReceiver(request, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        setPlaying(true)
    }

    fun abandon() {
        val request = current ?: return
        current = null
        context.unregisterReceiver(request)
        manager.abandonAudioFocusRequest(request.focus)
    }

    private inner class Request :
        BroadcastReceiver(),
        AudioManager.OnAudioFocusChangeListener {
        var interrupted = false
        val focus =
            AudioFocusRequest
                .Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes
                        .Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build(),
                ).setOnAudioFocusChangeListener(this)
                .build()

        override fun onReceive(
            context: Context,
            intent: Intent,
        ) {
            if (current === this && intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) stop()
        }

        override fun onAudioFocusChange(focusChange: Int) {
            if (current !== this) return
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    stop()
                }

                // Android lowers the volume itself for short sounds. TalkBack makes one whenever it speaks, so pausing
                // would change Pause to Play, which it reads out, which would pause again.
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    interrupted = true
                    setPlaying(false)
                }

                AudioManager.AUDIOFOCUS_GAIN -> {
                    if (interrupted) {
                        interrupted = false
                        setPlaying(true)
                    }
                }
            }
        }

        private fun stop() {
            abandon()
            setPlaying(false)
        }
    }
}
