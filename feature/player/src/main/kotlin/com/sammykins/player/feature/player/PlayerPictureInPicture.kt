package com.sammykins.player.feature.player

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.playback.PlaybackState
import java.util.UUID

/** Maps the system's floating window to the current player entry, without owning a second player. */
class PlayerPictureInPicture(
    private val activity: ComponentActivity,
) {
    internal var videoOnly by mutableStateOf(false)
        private set
    private var pinned = false
    private var frame: Rect? = null
    private var session: Session? = null

    internal val ownsPlaybackOnStop get() = pinned || activity.isInPictureInPictureMode

    internal fun attach(
        dismiss: () -> Unit,
        cues: PlaybackCues = PlaybackCues(),
        command: (Action) -> Unit,
    ): () -> Unit {
        val playback = Session(dismiss, cues, command)
        session = playback
        ContextCompat.registerReceiver(
            activity,
            playback.receiver,
            IntentFilter(playback.intentAction),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        return {
            activity.unregisterReceiver(playback.receiver)
            playback.actions.values.forEach(PendingIntent::cancel)
            if (session === playback) {
                session = null
                frame = null
                applyParams()
            }
        }
    }

    internal fun updateState(state: PlaybackState) {
        val playback = session ?: return
        if (playback.state == state) return
        playback.state = state
        applyParams()
    }

    internal fun updateFrame(bounds: Rect) {
        if (activity.isInPictureInPictureMode || bounds.isEmpty || frame == bounds) return
        frame = Rect(bounds)
        applyParams()
    }

    internal fun departing() {
        updateState(PlaybackState.Ended)
    }

    fun onUserLeaveHint() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && session?.state == PlaybackState.Playing) enter()
    }

    internal fun enter() {
        val state = session?.state
        if (state != PlaybackState.Playing && state != PlaybackState.Paused) return
        if (videoOnly || activity.isFinishing || frame == null) return
        if (activity.enterPictureInPictureMode(params())) videoOnly = true
    }

    fun onEntering() {
        if (session != null) videoOnly = true
    }

    fun onModeChanged(inPictureInPicture: Boolean) {
        val wasPinned = pinned
        pinned = inPictureInPicture
        // Android stops a dismissed pinned task before moving it out of PiP. Fullscreen expand stays
        // visible. A stopped task that's still pinned can just be a display going to sleep.
        if (wasPinned && !pinned && !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            session?.dismiss?.invoke()
        }
        videoOnly = pinned
    }

    private fun applyParams() = activity.setPictureInPictureParams(params())

    private fun params(): PictureInPictureParams {
        val playback = session
        val bounds = frame
        val builder = PictureInPictureParams.Builder()
        if (bounds != null) {
            val ratio = Rational(bounds.width(), bounds.height())
            val min = Rational(100, 239)
            val max = Rational(239, 100)
            builder.setAspectRatio(ratio.coerceIn(min, max))
            if (ratio in min..max) builder.setSourceRectHint(bounds)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(playback?.state == PlaybackState.Playing && bounds != null)
        }
        val actions =
            if (playback != null &&
                (playback.state == PlaybackState.Playing || playback.state == PlaybackState.Paused)
            ) {
                listOf(
                    playback.action(Action.Back),
                    playback.action(if (playback.state == PlaybackState.Playing) Action.Pause else Action.Play),
                    playback.action(Action.Forward),
                )
            } else {
                emptyList()
            }
        return builder.setActions(actions.take(activity.maxNumPictureInPictureActions)).build()
    }

    private inner class Session(
        val dismiss: () -> Unit,
        private val cues: PlaybackCues,
        private val command: (Action) -> Unit,
    ) {
        val intentAction = "${activity.packageName}.pip.${UUID.randomUUID()}"
        var state: PlaybackState = PlaybackState.Loading
        val actions = mutableMapOf<Action, PendingIntent>()
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    if (session === this@Session && activity.isInPictureInPictureMode) {
                        Action.entries.getOrNull(intent.getIntExtra("command", -1))?.let(command)
                    }
                }
            }

        fun action(action: Action): RemoteAction {
            val pending =
                actions.getOrPut(action) {
                    PendingIntent.getBroadcast(
                        activity,
                        action.ordinal,
                        Intent(intentAction).setPackage(activity.packageName).putExtra("command", action.ordinal),
                        PendingIntent.FLAG_IMMUTABLE,
                    )
                }
            val label =
                when (action) {
                    Action.Back -> "Skip back ${cues.skipBack.seconds} seconds"
                    Action.Forward -> "Skip forward ${cues.skipForward.seconds} seconds"
                    Action.Play, Action.Pause -> action.name
                }
            return RemoteAction(Icon.createWithResource(activity, action.icon), label, label, pending)
        }
    }

    internal enum class Action(
        val icon: Int,
    ) {
        Back(android.R.drawable.ic_media_rew),
        Play(android.R.drawable.ic_media_play),
        Pause(android.R.drawable.ic_media_pause),
        Forward(android.R.drawable.ic_media_ff),
    }
}
