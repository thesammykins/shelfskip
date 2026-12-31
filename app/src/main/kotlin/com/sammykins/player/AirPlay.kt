package com.sammykins.player

import android.content.Context
import android.os.SystemClock
import com.sammykins.player.diagnostics.Area
import com.sammykins.player.diagnostics.Diagnostics
import com.sammykins.player.diagnostics.Field
import com.sammykins.player.feature.player.CastMedia
import com.sammykins.player.feature.player.CastPlayback
import com.sammykins.player.feature.player.CastProtocol
import com.sammykins.player.feature.player.CastQuality
import com.sammykins.player.feature.player.CastState
import com.sammykins.player.feature.player.CastState.Failure
import com.sammykins.player.feature.player.CastStream
import com.sammykins.player.playback.PlaybackState
import io.github.aivanyuk.airkast.Airkast
import io.github.aivanyuk.airkast.AirkastException
import io.github.aivanyuk.airkast.AirkastSession
import io.github.aivanyuk.airkast.Compatibility
import io.github.aivanyuk.airkast.DisconnectReason
import io.github.aivanyuk.airkast.Media
import io.github.aivanyuk.airkast.MediaFormat
import io.github.aivanyuk.airkast.PlaybackInfo
import io.github.aivanyuk.airkast.Receiver
import io.github.aivanyuk.airkast.ReceiverEvent
import io.github.aivanyuk.airkast.Secret
import io.github.aivanyuk.airkast.android.Airkast
import io.github.aivanyuk.airkast.android.ReceiverDiscovery
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import io.github.aivanyuk.airkast.PlaybackState as ReceiverState

/**
 * Experimental, and built only while Settings has AirPlay on. airkast asks an Apple TV or a Mac to
 * play a URL from the same [CastStream] Google Cast uses. It mirrors no screen and speaks no FairPlay.
 */
internal fun airPlay(
    context: Context,
    media: CastMedia,
): CastPlayback = AirPlay(media, client(context), ReceiverDiscovery(context).receivers).controls

private var shared: Airkast? = null

/** One per process, made on the main thread. It names this sender Shelfskip and seals its pairings with the Keystore. */
private fun client(context: Context): Airkast =
    shared ?: Airkast(context) {
        // A Mac holds its first answer for the 15 seconds its "AirPlay Request" prompt stays up.
        requestTimeout = 20.seconds
        // It can take longer than airkast's ten seconds to start fetching an original.
        loadTimeout = 30.seconds
        logger = Request
    }.also { shared = it }

/**
 * Whether the receiver's viewer accepted this sender's request. A Mac answers the request to show
 * its code with an error when nobody accepts, and airkast 0.6.0 reads past that answer and asks for
 * a code the Mac never shows. The answer is in no result or exception, only in the client's own
 * request log, so it is read from there and nothing else is kept or printed. A line this does not
 * recognise leaves the answer unknown, and the sender carries on as airkast does.
 */
private object Request : Airkast.Logger {
    private val answer = Regex("""^POST /pair-pin-start -> \S+ (\d{3})\b""")

    @Volatile var accepted: Boolean? = null

    override val minLevel get() = Airkast.Logger.Level.Verbose

    override fun log(
        level: Airkast.Logger.Level,
        tag: String,
        message: String,
        error: Throwable?,
    ) {
        val status =
            answer
                .find(message)
                ?.groupValues
                ?.get(1)
                ?.toInt() ?: return
        accepted = status in 200..299
    }
}

/** How far a cast got, for the record a report is built from. */
private enum class Stage { Address, Connect, Stream, Load, Start, Playing }

private enum class Ending { Finished, Left }

private enum class Asked { Code, Password }

/**
 * The cast's steps in the local record, so a report says where one stopped. Kinds and counts only:
 * never a receiver's name or address, a title, a URL, a code or a password.
 */
private fun note(
    name: String,
    quality: CastQuality? = null,
    receiver: Receiver? = null,
    stage: Stage? = null,
    reason: Enum<*>? = null,
    stream: CastStream? = null,
    error: Throwable? = null,
) = Diagnostics.record(Area.Cast, name) {
    name(Field.Stage, stage)
    name(Field.Reason, reason)
    name(Field.Quality, quality?.format)
    name(Field.Receiver, receiver?.compatibility)
    stream?.let { flag(Field.Served, it.served) }
    number(Field.HttpStatus, (error as? AirkastException.Rejected)?.status)
    error?.let(::thrown)
}

/** Why a receiver that answered did not let this sender pair. */
private class Unpaired(
    val failure: Failure,
) : Exception()

/** Outlives a player entry just long enough to tell the receiver to stop. */
private val endings = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private var ending: Job? = null

/**
 * When a session last closed. A Mac asked to connect while it is still leaving its player plays
 * the next item with no picture, so the next connection waits this long after the last one closed.
 */
@Volatile private var closedAt = 0L
private const val SETTLE_MS = 2_500L

/** The least time between a receiver showing its code and this sender answering with one. */
private const val CODE_FLOOR_MS = 3_000L

private class AirPlay(
    private val media: CastMedia,
    private val client: Airkast,
    private val receivers: Flow<List<Receiver>>,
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
            watch = { found ->
                try {
                    receivers.collect { all -> found(all.any { it.isSupported }) }
                } catch (_: AirkastException) {
                    found(false)
                }
                awaitCancellation()
            },
        )

    /** A cancelled picker cannot receive a late connection or load result from a later attempt. */
    private inner class Attempt {
        private val scope = MainScope()
        private var scan: Job? = null
        private var polling: Job? = null
        private var receiver: Receiver? = null
        private var session: AirkastSession? = null
        private var relay: CastStream? = null
        private var autoplay = false
        private var checkpoint = 0L
        private var offered = 0
        private var ownerOnly = 0
        private var scanned = false
        private val active get() = attempt === this

        /** Once for each time the picker looked: how many receivers it could offer and how many it could only name. */
        private fun scanned() {
            if (scanned) return
            scanned = true
            Diagnostics.record(Area.Cast, "airplay-scan") {
                number(Field.Receivers, offered)
                number(Field.Restricted, ownerOnly)
            }
        }

        fun discover() {
            controls.quality = media.qualities.first()
            controls.state = CastState.Choosing(emptyList(), true)
            scan =
                scope.launch {
                    var found = emptyList<Receiver>()
                    var ownerOnly = emptyList<String>()
                    var searching = true

                    fun show() {
                        val devices =
                            found.map {
                                CastState.Device(
                                    it.name,
                                    it.id,
                                    CastProtocol.AirPlay,
                                ) { select(it) }
                            }
                        controls.state = CastState.Choosing(devices, searching, ownerOnly)
                    }
                    launch {
                        delay(10_000)
                        searching = false
                        scanned()
                        show()
                    }
                    try {
                        receivers.collect { all ->
                            // One that plays what is sent, after its code or its password where it asks for one.
                            found = all.filter { it.isSupported }
                            // A Mac that lets in its owner's Apple Account alone is named, not offered.
                            ownerOnly =
                                all.filter { it.compatibility == Compatibility.AccessRestricted }.map { it.name }
                            offered = found.size
                            this@Attempt.ownerOnly = ownerOnly.size
                            show()
                        }
                    } catch (e: AirkastException.NotPermitted) {
                        note("airplay-scan-failed", reason = Failure.Permission, error = e)
                        finish(false, Failure.Permission)
                    } catch (e: AirkastException) {
                        note("airplay-scan-failed", reason = Failure.Network, error = e)
                        finish(false, Failure.Network)
                    }
                }
        }

        private fun select(chosen: Receiver) {
            if (!active || receiver != null) return
            val quality = controls.quality
            if (quality.open == null) {
                note("airplay-failed", quality, chosen, reason = Failure.Unsupported)
                return finish(false, Failure.Unsupported)
            }
            val state = media.local.state.value
            if (state != PlaybackState.Playing && state != PlaybackState.Paused) return finish(false)
            receiver = chosen
            scanned()
            note("airplay-selected", quality, chosen)
            autoplay = state == PlaybackState.Playing
            media.local.pause()
            scan?.cancel()
            controls.state = CastState.Connecting(chosen.name)
            val position = media.local.positionMs.coerceIn(0, media.durationMs)
            scope.launch { start(chosen, quality, position, autoplay) }
        }

        fun choose(quality: CastQuality) {
            if (!active || controls.switching || quality == controls.quality || quality.open == null) return
            val state = controls.state
            if (state is CastState.Choosing) {
                controls.quality = quality
            } else if (state is CastState.Remote && session != null) {
                controls.switching = true
                scope.launch { start(checkNotNull(receiver), quality, state.positionMs, state.playing) }
            }
        }

        /**
         * Plays [quality] from [positionMs]. A Mac only pauses on a stop and queues a second item
         * behind the first, so a quality switch closes the session and opens another. The new stream
         * opens first: if it cannot, the stream that was playing still is.
         */
        private suspend fun start(
            to: Receiver,
            quality: CastQuality,
            positionMs: Long,
            playing: Boolean,
        ) {
            val old = session
            var connected: AirkastSession? = null
            var opened: CastStream? = null
            var stage = Stage.Address

            fun fail(
                failure: Failure,
                error: Throwable,
            ) {
                note("airplay-failed", quality, to, stage, failure, opened, error)
                if (old != null && session === old) {
                    controls.switching = false
                    controls.qualityFailed = true
                } else {
                    failed(failure)
                }
            }
            try {
                val address =
                    withContext(Dispatchers.IO) { InetAddress.getByName(to.host) } as? Inet4Address
                        ?: throw IOException("No IPv4 address")
                var from = positionMs
                if (old != null) {
                    stage = Stage.Stream
                    withContext(Dispatchers.IO) { opened = checkNotNull(quality.open)(address) }
                    checkNotNull(opened).format()
                    polling?.cancel()
                    from =
                        try {
                            old.playbackInfo().position?.inWholeMilliseconds
                        } catch (_: AirkastException) {
                            null
                        }?.takeIf { it in 0..media.durationMs } ?: positionMs
                    (controls.state as? CastState.Remote)?.let { controls.state = it.copy(positionMs = from) }
                    session = null
                    old.end()
                    relay?.close()
                    relay = null
                }
                ending?.join()
                delay((closedAt + SETTLE_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                // A quality switch never asks for the code again: it falls back to this device.
                stage = Stage.Connect
                val remote = if (old != null) client.connect(to) else connect(to)
                connected = remote
                note("airplay-connected", quality, to)
                // The first stream opens once the receiver has let this sender in, which can take a minute.
                stage = Stage.Stream
                if (opened == null) withContext(Dispatchers.IO) { opened = checkNotNull(quality.open)(address) }
                val stream = checkNotNull(opened)
                val format = stream.format()
                note("airplay-stream-opened", quality)
                stage = Stage.Load
                remote.load(Media(stream.url, from.milliseconds, format))
                note("airplay-loaded", quality, stream = stream)
                session = remote
                relay = stream
                controls.quality = quality
                polling = scope.launch { watch(remote, stream, quality, playing) }
            } catch (e: Unpaired) {
                fail(e.failure, e)
            } catch (e: UnsupportedOperationException) {
                fail(quality.preparationFailure, e)
            } catch (e: SecurityException) {
                fail(Failure.Permission, e)
            } catch (e: AirkastException.NotPermitted) {
                fail(Failure.Permission, e)
            } catch (e: AirkastException.Unreachable) {
                fail(Failure.Network, e)
            } catch (e: IOException) {
                fail(Failure.Network, e)
            } catch (e: AirkastException) {
                // Silence before the session opens is a request nobody accepted at the receiver.
                fail(
                    when {
                        connected == null -> Failure.Refused
                        opened?.served == true -> Failure.Unsupported
                        else -> Failure.Network
                    },
                    e,
                )
            } finally {
                val left = connected?.takeIf { it !== session }
                // A receiver that was told to load can start playing after this sender has gone.
                if (stage == Stage.Load) left?.let { ending = endings.launch { it.end() } } else left?.close()
                if (opened !== relay) opened?.close()
            }
        }

        /** A stream that never started ends the cast; one lost in a switch has no stream to go back to. */
        private fun failed(failure: Failure) {
            if (controls.switching) finish(false, Failure.Lost) else finish(true, failure)
        }

        /**
         * A Mac says it pairs without a code and then refuses to, so a refusal is answered with the
         * code on its screen. The pairing is kept, so it asks once. A request nobody accepted ends
         * here: pairing again would only put the request back on the receiver's screen.
         */
        private suspend fun connect(to: Receiver): AirkastSession {
            if (to.compatibility == Compatibility.NeedsPassword) return connectWithPassword(to)
            try {
                Request.accepted = null
                return client.connect(to)
            } catch (_: AirkastException.PairingFailed) {
                if (Request.accepted == false) throw Unpaired(Failure.Refused)
            }
            var rejected = false
            while (true) {
                try {
                    Request.accepted = null
                    client.pair(to, Secret.Pin) {
                        if (Request.accepted == false) throw Unpaired(Failure.Refused)
                        code(to.name, rejected)
                    }
                    break
                } catch (_: AirkastException.SecretRejected) {
                    // The receiver asks its viewer again and shows a code again, unless wrong ones have
                    // put it off pairing for a while.
                    rejected = true
                } catch (_: AirkastException.PairingFailed) {
                    throw Unpaired(if (Request.accepted == false) Failure.Refused else Failure.Busy)
                }
            }
            return client.connect(to)
        }

        /**
         * A receiver set to ask for a password pairs with it, and airkast keeps it with the pairing
         * and answers for the viewer after, so it is typed once. A wrong one is asked for again. A
         * receiver that has forgotten this sender refuses the kept pairing, which airkast then drops,
         * so one refusal is tried again and pairs afresh. A second is a receiver that has stopped
         * pairing for now, as after several wrong passwords.
         */
        private suspend fun connectWithPassword(to: Receiver): AirkastSession {
            var rejected = false
            var refused = false
            while (true) {
                try {
                    return client.connect(to) { secret ->
                        if (secret == Secret.Password) password(to.name, rejected) else code(to.name, rejected)
                    }
                } catch (_: AirkastException.SecretRejected) {
                    rejected = true
                } catch (_: AirkastException.PairingFailed) {
                    if (refused) throw Unpaired(Failure.Busy)
                    refused = true
                }
            }
        }

        private suspend fun password(
            name: String,
            rejected: Boolean,
        ): String {
            val typed = CompletableDeferred<String>()
            note("airplay-asked", reason = Asked.Password)
            controls.state = CastState.Password(name, rejected) { typed.complete(it) }
            return typed.await().also { controls.state = CastState.Connecting(name) }
        }

        private suspend fun code(
            name: String,
            rejected: Boolean,
        ): String {
            val typed = CompletableDeferred<String>()
            val asked = SystemClock.elapsedRealtime()
            note("airplay-asked", reason = Asked.Code)
            controls.state = CastState.Code(name, rejected) { typed.complete(it) }
            val code = typed.await()
            controls.state = CastState.Connecting(name)
            // A Mac that has just shown its code refuses one sent in the same instant.
            delay((asked + CODE_FLOOR_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0))
            return code
        }

        private suspend fun watch(
            playing: AirkastSession,
            stream: CastStream,
            quality: CastQuality,
            autoplay: Boolean,
        ) = coroutineScope {
            var started = false

            fun lost(error: Throwable? = null) {
                note(
                    "airplay-failed",
                    quality,
                    null,
                    if (started) Stage.Playing else Stage.Start,
                    Failure.Lost,
                    stream,
                    error,
                )
                finish(false, Failure.Lost)
            }
            launch {
                playing.events.collect { event ->
                    when (event) {
                        is ReceiverEvent.ItemEnded -> {
                            finish(false, finished = true)
                        }

                        // Back on the receiver's remote leaves its player to the sender.
                        ReceiverEvent.Back -> {
                            finish(false)
                        }

                        is ReceiverEvent.Disconnected -> {
                            if (event.reason != DisconnectReason.ClosedByApp) lost()
                        }

                        else -> {
                            Unit
                        }
                    }
                }
            }
            val deadline = SystemClock.elapsedRealtime() + 30_000
            var hold = !autoplay
            while (true) {
                val info =
                    try {
                        playing.playbackInfo()
                    } catch (e: AirkastException) {
                        return@coroutineScope lost(e)
                    }
                when (info.state) {
                    ReceiverState.Playing, ReceiverState.Paused -> {
                        if (hold && info.state == ReceiverState.Playing) {
                            hold = false
                            play(false)
                        } else {
                            // Only this stream's first picture ends a switch: the stream being
                            // replaced is still polled while the new one opens.
                            if (!started) {
                                controls.switching = false
                                note("airplay-playing", quality, stream = stream)
                            }
                            started = true
                            update(info, stream)
                        }
                    }

                    ReceiverState.Stopped -> {
                        // The poll can see the end of the title before the receiver's event says so.
                        val left = media.durationMs - ((controls.state as? CastState.Remote)?.positionMs ?: 0)
                        if (started) {
                            if (left > 5_000) return@coroutineScope lost()
                            return@coroutineScope finish(false, finished = true)
                        }
                    }

                    else -> {
                        Unit
                    }
                }
                if (!started && SystemClock.elapsedRealtime() > deadline) {
                    val failure = if (stream.served) Failure.Unsupported else Failure.Network
                    note("airplay-failed", quality, null, Stage.Start, failure, stream)
                    return@coroutineScope failed(failure)
                }
                delay(1_000)
            }
        }

        private fun update(
            info: PlaybackInfo,
            stream: CastStream,
        ) {
            if (!active || relay !== stream) return
            val previous = controls.state as? CastState.Remote
            val playing = info.state == ReceiverState.Playing
            val position =
                info.position?.inWholeMilliseconds?.coerceIn(0, media.durationMs)
                    ?: previous?.positionMs ?: media.local.positionMs
            controls.state = CastState.Remote(checkNotNull(receiver).name, position, playing, stream)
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
            val remote = session ?: return
            scope.launch {
                try {
                    if (playing) remote.play() else remote.pause()
                } catch (e: AirkastException) {
                    note("airplay-failed", stage = Stage.Playing, reason = Failure.Lost, stream = relay, error = e)
                    finish(false, Failure.Lost)
                }
            }
        }

        fun seek(position: Long) {
            val remote = session ?: return
            scope.launch {
                try {
                    remote.seek(position.milliseconds)
                } catch (e: AirkastException) {
                    note("airplay-failed", stage = Stage.Playing, reason = Failure.Lost, stream = relay, error = e)
                    finish(false, Failure.Lost)
                }
            }
        }

        fun finish(
            resume: Boolean,
            failure: Failure? = null,
            finished: Boolean = false,
        ) {
            if (!active) return
            attempt = null
            scope.cancel()
            scanned()
            if (failure == null && session != null) {
                note("airplay-ended", reason = if (finished) Ending.Finished else Ending.Left, stream = relay)
            }
            session?.let { ending = endings.launch { it.end() } }
            relay?.close()
            val last = controls.state as? CastState.Remote
            controls.switching = false
            controls.qualityFailed = false
            controls.state = failure ?: CastState.Local
            if (!closed && receiver != null) {
                media.handoff(last?.positionMs, resume && (last?.playing ?: autoplay), relay.takeIf { finished })
            }
        }
    }
}

/** Apple's players take MP4 and HLS, and sit in Loading on a WebM original. */
private fun CastStream.format() =
    when (contentType) {
        "video/mp4" -> MediaFormat.File
        "application/x-mpegURL" -> MediaFormat.Hls
        else -> throw UnsupportedOperationException("Not an AirPlay format")
    }

/** Closing alone leaves some receivers on their player, so say stop first. */
private suspend fun AirkastSession.end() {
    try {
        withTimeoutOrNull(3.seconds) { stop() }
    } catch (_: AirkastException) {
        // Already gone.
    } finally {
        close()
        closedAt = SystemClock.elapsedRealtime()
    }
}
