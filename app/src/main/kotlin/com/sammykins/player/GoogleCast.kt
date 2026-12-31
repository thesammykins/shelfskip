package com.sammykins.player

import android.content.Context
import android.os.SystemClock
import androidx.annotation.Keep
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.HlsSegmentFormat
import com.google.android.gms.cast.HlsVideoSegmentFormat
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.sammykins.player.feature.player.CastMedia
import com.sammykins.player.feature.player.CastPlayback
import com.sammykins.player.feature.player.CastProtocol
import com.sammykins.player.feature.player.CastQuality
import com.sammykins.player.feature.player.CastState
import com.sammykins.player.feature.player.CastState.Failure
import com.sammykins.player.feature.player.CastStream
import com.sammykins.player.playback.PlaybackState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.Inet4Address
import kotlin.coroutines.resume

@Keep
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions =
        CastOptions
            .Builder()
            .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            // A relay belongs to one live player entry. Never rejoin a previous viewer's session.
            .setResumeSavedSession(false)
            .setEnableReconnectionService(false)
            .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider> = emptyList()
}

internal fun googleCast(
    context: Context,
    media: CastMedia,
): CastPlayback? {
    if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) !=
        ConnectionResult.SUCCESS
    ) {
        return null
    }
    return GoogleCast(context, media).controls
}

private class GoogleCast(
    private val context: Context,
    private val media: CastMedia,
) {
    private var attempt: Attempt? = null
    private var closed = false
    val controls: CastPlayback =
        CastPlayback(
            qualities = media.qualities,
            choose = { quality -> attempt?.choose(quality) },
            discover = {
                if (!closed && attempt == null) {
                    val next = Attempt()
                    attempt = next
                    next.discover()
                }
            },
            play = { playing -> attempt?.play(playing) },
            seek = { position -> attempt?.seek(position.coerceIn(0, media.durationMs)) },
            leave = { resume ->
                attempt?.finish(resume)
                controls.state = CastState.Local
            },
            close = {
                closed = true
                attempt?.finish(false)
            },
            watch = ::watch,
        )

    /** Passive discovery, on the main thread. The picker asks for its own active scan. */
    private suspend fun watch(found: (Boolean) -> Unit) {
        val sdk = shared() ?: return found(false)
        val selector = sdk.mergedSelector ?: return found(false)
        val router = MediaRouter.getInstance(context)
        val changes =
            object : MediaRouter.Callback() {
                fun report() = found(router.routes.any { it.plays(selector) })

                override fun onRouteAdded(
                    router: MediaRouter,
                    route: MediaRouter.RouteInfo,
                ) = report()

                override fun onRouteRemoved(
                    router: MediaRouter,
                    route: MediaRouter.RouteInfo,
                ) = report()

                override fun onRouteChanged(
                    router: MediaRouter,
                    route: MediaRouter.RouteInfo,
                ) = report()
            }
        router.addCallback(selector, changes, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
        try {
            changes.report()
            awaitCancellation()
        } finally {
            router.removeCallback(changes)
        }
    }

    private suspend fun shared(): CastContext? =
        suspendCancellableCoroutine { waiting ->
            try {
                CastContext
                    .getSharedInstance(context, Dispatchers.IO.asExecutor())
                    .addOnSuccessListener { waiting.resume(it) }
                    .addOnFailureListener { waiting.resume(null) }
            } catch (_: IllegalStateException) {
                waiting.resume(null)
            }
        }

    /** A receiver this player can put a picture on. */
    private fun MediaRouter.RouteInfo.plays(selector: MediaRouteSelector) =
        isEnabled && !isDefault && matchesSelector(selector) &&
            CastDevice.getFromBundle(extras)?.hasCapability(CastDevice.CAPABILITY_VIDEO_OUT) != false

    /** A cancelled picker cannot receive a late session start or load result from a later attempt. */
    private inner class Attempt : SessionManagerListener<CastSession> {
        private val scope = MainScope()
        private var cast: CastContext? = null
        private var router: MediaRouter? = null
        private var route: MediaRouter.RouteInfo? = null
        private var session: CastSession? = null
        private var client: RemoteMediaClient? = null
        private var relay: CastStream? = null
        private var previousRelay: CastStream? = null
        private var requested: CastQuality = media.qualities.first()
        private var timeout: Job? = null
        private var autoplay = false
        private var checkpoint = 0L
        private val active get() = attempt === this
        private val routes =
            object : MediaRouter.Callback() {
                override fun onRouteAdded(
                    router: MediaRouter,
                    route: MediaRouter.RouteInfo,
                ) = refresh()

                override fun onRouteRemoved(
                    router: MediaRouter,
                    route: MediaRouter.RouteInfo,
                ) = refresh()

                override fun onRouteChanged(
                    router: MediaRouter,
                    route: MediaRouter.RouteInfo,
                ) = refresh()
            }

        fun discover() {
            controls.quality = media.qualities.first()
            controls.state = CastState.Choosing(emptyList(), true)
            timeout =
                scope.launch {
                    delay(10_000)
                    if (cast == null) finish(false, Failure.Unavailable) else refresh(false)
                }
            try {
                CastContext
                    .getSharedInstance(context, Dispatchers.IO.asExecutor())
                    .addOnFailureListener { finish(false, Failure.Unavailable) }
                    .addOnSuccessListener { sdk ->
                        if (!active) return@addOnSuccessListener
                        cast = sdk
                        val browser = MediaRouter.getInstance(context)
                        router = browser
                        val selector =
                            sdk.mergedSelector ?: return@addOnSuccessListener finish(false, Failure.Unavailable)
                        browser.addCallback(selector, routes, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
                        refresh()
                    }
            } catch (_: IllegalStateException) {
                finish(false, Failure.Unavailable)
            }
        }

        private fun refresh(searching: Boolean = (controls.state as? CastState.Choosing)?.searching == true) {
            if (!active || route != null) return
            val selector = cast?.mergedSelector ?: return
            val devices =
                router
                    ?.routes
                    .orEmpty()
                    .filter { it.plays(selector) }
                    .map { CastState.Device(it.name, it.id, CastProtocol.Google) { select(it) } }
            controls.state = CastState.Choosing(devices, searching)
        }

        private fun select(selected: MediaRouter.RouteInfo) {
            if (!active || route != null) return
            val manager = cast?.sessionManager ?: return finish(false, Failure.Unavailable)
            if (selected !in router?.routes.orEmpty() || !selected.isEnabled) return finish(false, Failure.Network)
            if (controls.quality.open == null) return finish(false, Failure.Unsupported)
            val state = media.local.state.value
            if (state != PlaybackState.Playing && state != PlaybackState.Paused) return finish(false)
            route = selected
            autoplay = state == PlaybackState.Playing
            media.local.pause()
            controls.state = CastState.Connecting(selected.name)
            timeout?.cancel()
            timeout =
                scope.launch {
                    delay(30_000)
                    failedLoad()
                }
            manager.addSessionManagerListener(this, CastSession::class.java)
            val current = manager.currentCastSession
            if (selected.isSelected && current?.isConnected == true) {
                load(current)
            } else {
                selected.select()
            }
            router?.removeCallback(routes)
        }

        private fun load(connected: CastSession) {
            if (!active || session != null || router?.selectedRoute != route) return
            session = connected
            startStream(connected, controls.quality)
        }

        fun choose(quality: CastQuality) {
            if (!active || controls.switching || quality == controls.quality || quality.open == null) return
            if (controls.state is CastState.Choosing) {
                controls.quality = quality
            } else if (controls.state is CastState.Remote) {
                controls.switching = true
                startStream(checkNotNull(session), quality)
            }
        }

        private fun startStream(
            connected: CastSession,
            quality: CastQuality,
        ) {
            val address = connected.castDevice?.inetAddress as? Inet4Address ?: return finish(true, Failure.Network)
            val remote = connected.remoteMediaClient ?: return finish(true, Failure.Unavailable)
            scope.launch {
                var opened: CastStream? = null
                try {
                    withContext(Dispatchers.IO) {
                        opened = checkNotNull(quality.open)(address)
                    }
                    val stream = checkNotNull(opened)
                    val last = controls.state as? CastState.Remote
                    val position =
                        if (last != null) {
                            if (remote.mediaInfo?.contentId != relay?.url) {
                                return@launch finish(false, Failure.Lost, end = false)
                            }
                            previousRelay = relay
                            timeout =
                                scope.launch {
                                    delay(30_000)
                                    failedLoad()
                                }
                            remote.approximateStreamPosition.takeIf { it in 0..media.durationMs } ?: last.positionMs
                        } else {
                            media.local.positionMs.coerceIn(0, media.durationMs)
                        }
                    relay = stream
                    requested = quality
                    val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_GENERIC)
                    metadata.putString(MediaMetadata.KEY_TITLE, media.title)
                    val info =
                        MediaInfo
                            .Builder(stream.url)
                            .setContentType(stream.contentType)
                            .apply {
                                if (stream.fragmentedMp4) {
                                    setHlsSegmentFormat(HlsSegmentFormat.FMP4)
                                    setHlsVideoSegmentFormat(HlsVideoSegmentFormat.FMP4)
                                }
                            }.setMetadata(metadata)
                            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
                            .setStreamDuration(media.durationMs)
                            .build()
                    val request =
                        MediaLoadRequestData
                            .Builder()
                            .setMediaInfo(info)
                            .setCurrentTime(position)
                            .setAutoplay(last?.playing ?: autoplay)
                            .build()
                    if (client == null) {
                        client = remote
                        remote.registerCallback(callback)
                        remote.addProgressListener(progress, 1_000)
                    }
                    remote.load(request).setResultCallback {
                        if (!active || stream !== relay) return@setResultCallback
                        if (!it.status.isSuccess) failedLoad() else update()
                    }
                } catch (_: UnsupportedOperationException) {
                    preparationFailed(quality.preparationFailure)
                } catch (_: IOException) {
                    preparationFailed(Failure.Network)
                } catch (_: SecurityException) {
                    preparationFailed(Failure.Permission)
                } finally {
                    if (opened !== relay) opened?.close()
                }
            }
        }

        private fun preparationFailed(failure: Failure) {
            if (!active) return
            if (controls.state is CastState.Remote) {
                controls.switching = false
                controls.qualityFailed = true
            } else {
                finish(true, failure)
            }
        }

        private val callback =
            object : RemoteMediaClient.Callback() {
                override fun onStatusUpdated() = update()
            }
        private val progress = RemoteMediaClient.ProgressListener { _, _ -> update() }

        private fun failedLoad() {
            val old = previousRelay
            if (old != null && client?.mediaInfo?.contentId == old.url) {
                timeout?.cancel()
                relay?.close()
                relay = old
                previousRelay = null
                requested = controls.quality
                controls.switching = false
                controls.qualityFailed = true
                update()
            } else if (controls.state is CastState.Remote) {
                finish(false, Failure.Lost)
            } else {
                finish(true, if (relay?.served == true) Failure.Unsupported else Failure.Network)
            }
        }

        private fun update() {
            if (!active) return
            val remote = client ?: return
            val previous = controls.state as? CastState.Remote
            val status = remote.mediaStatus
            if (previousRelay != null && (status == null || status.mediaInfo?.contentId == previousRelay?.url)) return
            if (status == null || status.mediaInfo?.contentId != relay?.url) {
                if (previous != null) finish(false, Failure.Lost, end = false)
                return
            }
            val playing =
                when (status.playerState) {
                    MediaStatus.PLAYER_STATE_PLAYING -> {
                        true
                    }

                    MediaStatus.PLAYER_STATE_PAUSED -> {
                        false
                    }

                    MediaStatus.PLAYER_STATE_IDLE -> {
                        when (status.idleReason) {
                            MediaStatus.IDLE_REASON_FINISHED -> finish(false, finished = true)
                            MediaStatus.IDLE_REASON_ERROR -> failedLoad()
                            MediaStatus.IDLE_REASON_INTERRUPTED -> finish(false, Failure.Lost, end = false)
                            else -> finish(false)
                        }
                        return
                    }

                    else -> {
                        return
                    }
                }
            if (previousRelay != null) {
                previousRelay?.close()
                previousRelay = null
                controls.quality = requested
                controls.switching = false
            }
            timeout?.cancel()
            val position =
                remote.approximateStreamPosition.takeIf { it >= 0 }?.coerceAtMost(media.durationMs)
                    ?: previous?.positionMs ?: media.local.positionMs
            val stream = relay ?: return
            controls.state = CastState.Remote(checkNotNull(route).name, position, playing, stream)
            val now = SystemClock.elapsedRealtime()
            if (previous?.stream !== stream || playing != previous.playing ||
                (!playing && position != previous.positionMs) ||
                (playing && now - checkpoint >= 10_000)
            ) {
                checkpoint = now
                media.bookmark(position)
            }
        }

        fun play(playing: Boolean) {
            val remote = client ?: return
            if (remote.mediaInfo?.contentId != relay?.url) return
            val command = if (playing) remote.play() else remote.pause()
            command.setResultCallback { result ->
                if (!result.status.isSuccess && result.status.statusCode != CastStatusCodes.REPLACED) {
                    finish(false, Failure.Lost)
                }
            }
        }

        fun seek(position: Long) {
            val remote = client ?: return
            if (remote.mediaInfo?.contentId != relay?.url) return
            remote.seek(MediaSeekOptions.Builder().setPosition(position).build()).setResultCallback {
                if (it.status.isSuccess) {
                    update()
                } else if (it.status.statusCode != CastStatusCodes.REPLACED) {
                    finish(false, Failure.Lost)
                }
            }
        }

        fun finish(
            resume: Boolean,
            failure: Failure? = null,
            end: Boolean = true,
            finished: Boolean = false,
        ) {
            if (!active) return
            attempt = null
            scope.cancel()
            router?.removeCallback(routes)
            val manager = cast?.sessionManager
            manager?.removeSessionManagerListener(this, CastSession::class.java)
            val remote = client
            remote?.unregisterCallback(callback)
            remote?.removeProgressListener(progress)
            val last = controls.state as? CastState.Remote
            val ownsMedia = remote?.mediaInfo?.contentId?.let { it == relay?.url || it == previousRelay?.url } == true
            val latest =
                if (ownsMedia && last != null && failure == null && !closed) {
                    remote.approximateStreamPosition.takeIf { it in 0..media.durationMs }
                } else {
                    null
                }
            if (end && route != null && router?.selectedRoute == route &&
                (session == null || manager?.currentCastSession === session)
            ) {
                manager?.endCurrentSession(ownsMedia)
            }
            relay?.close()
            previousRelay?.close()
            controls.switching = false
            controls.qualityFailed = false
            controls.state = failure ?: CastState.Local
            if (!closed && route != null) {
                media.handoff(
                    latest ?: last?.positionMs,
                    resume && (last?.playing ?: autoplay),
                    relay.takeIf { finished },
                )
            }
        }

        override fun onSessionStarted(
            session: CastSession,
            sessionId: String,
        ) = load(session)

        override fun onSessionResumed(
            session: CastSession,
            wasSuspended: Boolean,
        ) = load(session)

        override fun onSessionStartFailed(
            session: CastSession,
            error: Int,
        ) = finish(true, Failure.Network, end = false)

        override fun onSessionResumeFailed(
            session: CastSession,
            error: Int,
        ) = finish(false, Failure.Lost, end = false)

        override fun onSessionEnded(
            session: CastSession,
            error: Int,
        ) {
            if (session === this.session) finish(false, Failure.Lost, end = false)
        }

        override fun onSessionSuspended(
            session: CastSession,
            reason: Int,
        ) {
            if (session === this.session) finish(false, Failure.Lost)
        }

        override fun onSessionStarting(session: CastSession) = Unit

        override fun onSessionResuming(
            session: CastSession,
            sessionId: String,
        ) = Unit

        override fun onSessionEnding(session: CastSession) = Unit
    }
}
