package com.sammykins.player.playback

import android.app.Activity
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import java.util.UUID

/** The playback entry owns the decoder. Media3 owns the notification and foreground lifetime. */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    internal inner class LocalBinder : Binder() {
        val service get() = this@PlaybackService
    }

    override fun onBind(intent: Intent?): IBinder? = super.onBind(intent) ?: LocalBinder()

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = sessions.singleOrNull()

    override fun onTaskRemoved(rootIntent: Intent?) = pauseAllPlayersAndStopSelf()
}

/** A disposable connection, never an instruction to start a new title or restore a previous viewer. */
@OptIn(UnstableApi::class)
class SystemPlayback(
    activity: Activity,
    private val engine: OriginalPlayback,
    title: Title,
    cues: PlaybackCues,
    enabled: () -> Boolean,
    seek: (Long) -> Unit,
    stop: () -> Unit,
) : ServiceConnection,
    AutoCloseable {
    private val context = activity.applicationContext
    private var service: PlaybackService? = null
    private var closed = false
    private val controls = SessionPlayer(engine, title, cues, { !closed && enabled() }, seek, stop)
    private val open =
        PendingIntent.getActivity(
            context,
            activity.taskId,
            Intent(activity, activity.javaClass)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
    private val session =
        MediaSession
            .Builder(context, controls)
            .setId(UUID.randomUUID().toString())
            .setSessionActivity(open)
            .setMediaButtonPreferences(
                listOf(
                    CommandButton
                        .Builder(CommandButton.ICON_STOP)
                        .setDisplayName("Stop")
                        .setPlayerCommand(Player.COMMAND_STOP)
                        .setSlots(CommandButton.SLOT_FORWARD, CommandButton.SLOT_OVERFLOW)
                        .build(),
                ),
            ).build()

    init {
        engine.player.addListener(controls)
        context.bindService(Intent(context, PlaybackService::class.java), this, Context.BIND_AUTO_CREATE)
    }

    override fun onServiceConnected(
        name: ComponentName,
        binder: IBinder,
    ) {
        if (closed) return
        service = (binder as PlaybackService.LocalBinder).service.also { it.addSession(session) }
    }

    override fun onServiceDisconnected(name: ComponentName) {
        service = null
    }

    override fun close() {
        closed = true
        engine.player.removeListener(controls)
        session.release()
        service?.let { if (it.sessions.none { active -> active !== session }) it.stopSelf() }
        context.unbindService(this)
    }
}

/** Publish only the displayed title and clock. Never pass the source, server URI or file metadata to controllers. */
@OptIn(UnstableApi::class)
private class SessionPlayer(
    private val engine: OriginalPlayback,
    private val title: Title,
    private val cues: PlaybackCues,
    private val enabled: () -> Boolean,
    private val seek: (Long) -> Unit,
    private val dismiss: () -> Unit,
) : SimpleBasePlayer(engine.player.applicationLooper),
    Player.Listener {
    private var discontinuity: Int? = null
    private val item =
        MediaItem
            .Builder()
            .setMediaMetadata(
                MediaMetadata
                    .Builder()
                    .setTitle(title.name)
                    // Android reads a missing artist aloud as "Slack Water by null".
                    .setArtist((title.kind as? TitleKind.Episode)?.show.orEmpty())
                    .build(),
            ).build()

    override fun getState(): State {
        val player = engine.player
        val duration = engine.durationMs ?: title.durationMs
        val seekable = player.isCurrentMediaItemSeekable && duration > 0
        val commands =
            Player.Commands
                .Builder()
                .addAll(
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_METADATA,
                    Player.COMMAND_GET_TIMELINE,
                    Player.COMMAND_PLAY_PAUSE,
                    Player.COMMAND_STOP,
                ).addIf(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, seekable)
                .addIf(Player.COMMAND_SEEK_BACK, seekable)
                .addIf(Player.COMMAND_SEEK_FORWARD, seekable)
                .build()
        val video =
            MediaItemData
                .Builder(0)
                .setMediaItem(item)
                .setIsSeekable(seekable)
                .setDurationUs(if (duration > 0) Util.msToUs(duration) else C.TIME_UNSET)
                .build()
        return State
            .Builder()
            .setAvailableCommands(commands)
            .setPlaylist(listOf(video))
            .setPlaybackState(player.playbackState)
            .setPlayWhenReady(player.playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackSuppressionReason(player.playbackSuppressionReason)
            .setPlaybackParameters(player.playbackParameters)
            .setContentPositionMs { engine.positionMs }
            .setSeekBackIncrementMs(cues.skipMs(forward = false))
            .setSeekForwardIncrementMs(cues.skipMs(forward = true))
            .apply { discontinuity?.let { setPositionDiscontinuity(it, engine.positionMs) } }
            .build()
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        discontinuity = reason
    }

    override fun onEvents(
        player: Player,
        events: Player.Events,
    ) {
        invalidateState()
        discontinuity = null
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean) =
        Futures.immediateVoidFuture().also {
            if (enabled()) {
                if (playWhenReady) engine.play() else engine.pause()
            }
        }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ) = Futures.immediateVoidFuture().also {
        if (enabled()) seek(positionMs.coerceIn(0, engine.durationMs ?: title.durationMs))
    }

    override fun handleStop() = Futures.immediateVoidFuture().also { if (enabled()) dismiss() }
}
