package com.sammykins.player.core.designsystem

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LifecycleResumeEffect

enum class Cue { Move, Tap, Open, Back }

/** One voice for the window and its dialogs. A navigation note replaces the tail of the welcome. */
class Feedback internal constructor(
    private val context: Context,
    private val touch: Boolean,
    private val haptics: HapticFeedback,
) {
    private var pool: SoundPool? = null
    private val samples = mutableMapOf<Int, Int>()
    private var pendingArrival: Int? = null
    private var arrivalDeadline = 0L
    private var stream = 0

    internal fun start(motion: Boolean) {
        val attributes =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        val sounds =
            SoundPool
                .Builder()
                .setMaxStreams(1)
                .setAudioAttributes(attributes)
                .build()
        pool = sounds
        val loading = mutableMapOf<Int, Int>()
        sounds.setOnLoadCompleteListener { source, sample, status ->
            if (source !== pool) return@setOnLoadCompleteListener
            val note = loading.remove(sample) ?: return@setOnLoadCompleteListener
            if (status == 0) samples[note] = sample
            if (pendingArrival == note) {
                pendingArrival = null
                if (status == 0 && SystemClock.elapsedRealtime() < arrivalDeadline) play(note, null)
            }
        }

        fun load(note: Int) {
            loading[sounds.load(context, note, 1)] = note
        }
        // OpeningHome skips the welcome with animations off. Keep the navigation cues available.
        if (motion) {
            load(R.raw.splice)
            load(R.raw.overture)
        }
        if (!touch) load(R.raw.step)
        load(R.raw.tap)
        load(R.raw.open)
        load(R.raw.back)
    }

    internal fun stop() {
        pendingArrival = null
        if (stream != 0) pool?.stop(stream)
        stream = 0
    }

    internal fun release() {
        stop()
        pool?.release()
        pool = null
        samples.clear()
    }

    internal fun arrive(reveal: Boolean) = play(if (reveal) R.raw.overture else R.raw.splice, null)

    fun move(event: KeyEvent) {
        if (event.nativeKeyEvent.repeatCount == 0) play(Cue.Move)
    }

    fun action(
        cue: Cue,
        onClick: () -> Unit,
    ): () -> Unit =
        {
            play(cue)
            onClick()
        }

    fun play(cue: Cue) {
        val note =
            when (cue) {
                Cue.Move -> if (touch) R.raw.tap else R.raw.step
                Cue.Tap -> R.raw.tap
                Cue.Open -> R.raw.open
                Cue.Back -> R.raw.back
            }
        play(note, HapticFeedbackType.SegmentTick)
    }

    internal fun longPress() = play(R.raw.open, HapticFeedbackType.LongPress)

    private fun play(
        note: Int,
        haptic: HapticFeedbackType?,
    ) {
        pendingArrival = null
        val sounds = pool ?: return
        if (context.getSystemService(AudioManager::class.java)?.isMusicActive != false) return
        if (touch && haptic != null) haptics.performHapticFeedback(haptic)
        if (Settings.System.getInt(context.contentResolver, Settings.System.SOUND_EFFECTS_ENABLED, 1) == 0) return
        val sample = samples[note]
        if (sample != null) {
            stream = sounds.play(sample, 1f, 1f, 1, 0, 1f)
        } else if (haptic == null) {
            // A cached Home can beat the decoder. Only the welcome may catch up during the fade.
            pendingArrival = note
            arrivalDeadline = SystemClock.elapsedRealtime() + 160
        }
    }
}

@Composable
internal fun rememberFeedback(
    input: Input,
    playbackActive: Boolean,
    motion: Boolean,
): Feedback {
    val context = LocalContext.current.applicationContext
    val haptics = LocalHapticFeedback.current
    val feedback = remember(context, input, haptics) { Feedback(context, input == Input.Touch, haptics) }
    if (!LocalInspectionMode.current && !playbackActive) {
        LifecycleResumeEffect(feedback, motion) {
            feedback.start(motion)
            onPauseOrDispose { feedback.release() }
        }
    }
    return feedback
}

/** Run after text fields and screen-specific key handlers. Automatic focus requests never come through here. */
@Composable
internal fun FeedbackWindow(content: @Composable () -> Unit) {
    val view = LocalView.current
    DisposableEffect(view) {
        // Compose also sends Android's default click and arrow sounds to this view.
        val enabled = view.isSoundEffectsEnabled
        view.isSoundEffectsEnabled = false
        onDispose { view.isSoundEffectsEnabled = enabled }
    }
    val feedback = PlayerTheme.feedback
    val focus = LocalFocusManager.current
    val playback = LocalPlaybackActive.current
    val keys =
        Modifier.onKeyEvent { event ->
            if (playback || event.type != KeyEventType.KeyDown) return@onKeyEvent false
            val direction =
                when (event.key) {
                    Key.DirectionLeft -> FocusDirection.Left
                    Key.DirectionRight -> FocusDirection.Right
                    Key.DirectionUp -> FocusDirection.Up
                    Key.DirectionDown -> FocusDirection.Down
                    else -> return@onKeyEvent false
                }
            if (focus.moveFocus(direction)) feedback.move(event)
            true
        }
    // Glass can't blur what is in another window, so a dialog's panels are solid.
    CompositionLocalProvider(LocalGlassSource provides null) {
        Box(Modifier.freshPresses().then(keys), propagateMinConstraints = true) { content() }
    }
}
