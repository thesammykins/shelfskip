package com.sammykins.player.feature.livetv

import android.content.Context
import android.os.StatFs
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.sammykins.player.core.designsystem.ArrowSkip
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.KeepScreenOn
import com.sammykins.player.core.designsystem.PlayToggle
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerShell
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.SkipOverlay
import com.sammykins.player.core.designsystem.SkipSignal
import com.sammykins.player.core.designsystem.SkipTimeline
import com.sammykins.player.core.designsystem.Timeline
import com.sammykins.player.core.designsystem.time
import com.sammykins.player.jellyfin.JellyfinLiveStream
import com.sammykins.player.playback.LiveBuffer
import com.sammykins.player.playback.Original
import com.sammykins.player.playback.OriginalPlayback
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.PlaybackSpeed
import com.sammykins.player.playback.PlaybackState
import com.sammykins.player.plex.PlayState
import com.sammykins.player.plex.PlexHttpException
import com.sammykins.player.plex.PlexLiveStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.Closeable
import java.io.IOException
import kotlin.math.abs

internal class Broadcast private constructor(
    private val stream: Original.Stream,
    private val session: Closeable,
) : Closeable {
    constructor(plex: PlexLiveStream) : this(Original.Stream(plex.url, plex.calls), plex)
    constructor(jellyfin: JellyfinLiveStream) : this(Original.Stream(jellyfin.url, jellyfin.calls), jellyfin)

    /** Whether the viewer had it playing, so that a retuned channel doesn't start by itself. */
    var playing = true
        private set

    /**
     * The same IO scope owns the tune, any reader, and the release, even if Back interrupts opening. Returns true if
     * the stream was cut.
     */
    suspend fun play(
        context: Context,
        output: PlaybackOutput,
        autoplay: Boolean,
        display: (OriginalPlayback?) -> Unit,
    ): Boolean {
        val local =
            if (session is JellyfinLiveStream) {
                val cache = context.cacheDir
                try {
                    LiveBuffer.open(cache, StatFs(cache.path).availableBytes)
                } catch (_: IOException) {
                    // The live stream still works when the device can't store a rewind window.
                    null
                }
            } else {
                null
            }
        playing = autoplay
        return local.use { buffer ->
            coroutineScope {
                val reader = buffer?.let { stream.calls.newCall(Request.Builder().url(stream.url).build()) }
                if (reader != null) launch { buffer.fill(reader) { (session as JellyfinLiveStream).lost } }
                try {
                    withContext(Dispatchers.Main.immediate) {
                        val normal = output.copy(speed = PlaybackSpeed.Normal)
                        val player =
                            OriginalPlayback(
                                context,
                                stream,
                                output = normal,
                                autoplay = autoplay,
                                liveBuffer = buffer,
                                live = true,
                            )
                        player.use {
                            display(player)
                            try {
                                follow(player)
                            } finally {
                                display(null)
                            }
                        }
                    }
                } finally {
                    reader?.cancel()
                }
            }
        }
    }

    private suspend fun follow(player: OriginalPlayback): Boolean {
        var last: PlayState? = null
        var sent = 0L
        while (true) {
            when (val now = player.state.value) {
                PlaybackState.Ended -> {
                    return session is JellyfinLiveStream
                }

                is PlaybackState.Failed -> {
                    return session is JellyfinLiveStream &&
                        now.recovery == PlaybackState.Failed.Recovery.RetryOriginal
                }

                PlaybackState.CannotShowHdrCorrectly -> {
                    return false
                }

                else -> {
                    Unit
                }
            }
            playing = player.playWhenReady
            val state = if (playing) PlayState.PLAYING else PlayState.PAUSED
            if (session is PlexLiveStream && (last != state || System.nanoTime() - sent >= 10_000_000_000L)) {
                val position = player.positionMs
                sent = System.nanoTime()
                try {
                    withContext(Dispatchers.IO) { session.report(state, position) }
                } catch (e: IOException) {
                    // Plex keeps the session for minutes without a report, so it can miss one. A refusal is final.
                    if (e is PlexHttpException && e.status in setOf(401, 403, 404, 498)) throw e
                }
                last = state
            }
            delay(250)
        }
    }

    override fun close() = session.close()
}

@Composable
internal fun LivePlayer(
    station: Station,
    tuner: Mutex,
    output: PlaybackOutput,
    title: String?,
    record: ButtonAction?,
    covered: Boolean,
    guide: () -> Unit,
    back: () -> Unit,
) {
    val context = LocalContext.current
    KeepScreenOn()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var engine by remember { mutableStateOf<OriginalPlayback?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(station, lifecycle, attempt) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            failed = false
            try {
                tuner.withLock {
                    withContext(Dispatchers.IO) {
                        var autoplay = true
                        keepWatching(station.tune) { live ->
                            try {
                                live.play(context, output, autoplay) { engine = it }
                            } finally {
                                autoplay = live.playing
                            }
                        }
                    }
                }
                failed = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
    }
    if (covered) return
    val player = engine
    when {
        failed -> {
            TvMessage(
                "Can’t play this channel",
                station.label,
                back,
                listOf(ButtonAction("Try again", { attempt++ })),
            )
        }

        player == null -> {
            WaitForTv()
        }

        else -> {
            LiveControls(player, title, station.label, record, guide, back)
        }
    }
}

/** Within this of the newest picture counts as live. */
private const val LIVE_MS = 6_000L

internal data class LiveClock(
    val playing: Boolean,
    val position: Long,
    val first: Long,
    val edge: Long?,
) {
    val length = ((edge ?: first) - first).coerceAtLeast(0)
    val live = (edge ?: position) - position <= LIVE_MS
    val fraction = if (length > 0) ((position - first).toFloat() / length).coerceIn(0f, 1f) else 1f
}

@Composable
private fun LiveControls(
    player: OriginalPlayback,
    title: String?,
    channel: String,
    record: ButtonAction?,
    guide: () -> Unit,
    back: () -> Unit,
) {
    fun clock() = LiveClock(player.playWhenReady, player.livePositionMs, player.liveStartMs, player.liveEdgeMs)
    val clock by produceState(clock(), player) {
        while (true) {
            value = clock()
            delay(250)
        }
    }
    var visible by remember { mutableStateOf(true) }
    var interaction by remember { mutableIntStateOf(0) }
    LaunchedEffect(visible, interaction, clock.playing) {
        if (visible && clock.playing) {
            delay(5500)
            visible = false
        }
    }

    fun toggle() {
        interaction++
        if (player.playWhenReady) player.pause() else player.play()
    }
    val skips = remember { SkipSignal() }
    val arrows =
        remember(player) {
            ArrowSkip({ player.livePositionMs }) { at ->
                player.seekLive(at.takeIf { it < (player.liveEdgeMs ?: 0) })
            }
        }
    var aimed by remember { mutableLongStateOf(0) }

    /** False when there is nothing to skip to, so the key shows the controls instead. */
    fun skip(
        forward: Boolean,
        repeats: Int,
    ): Boolean {
        val now = clock()
        if (now.edge == null || now.length == 0L) return false
        if (forward && repeats == 0 && now.live) return false
        val (from, to) = arrows.press(forward, repeats, now.first..now.edge)
        aimed = to
        skips.show(forward, abs(to - from))
        return true
    }
    val hidden = remember { FocusRequester() }
    Box(
        Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { event ->
            if (!visible && (event.key == Key.DirectionLeft || event.key == Key.DirectionRight)) {
                if (event.type == KeyEventType.KeyUp) {
                    arrows.release()
                    return@onPreviewKeyEvent true
                }
                if (skip(event.key == Key.DirectionRight, event.nativeKeyEvent.repeatCount)) {
                    return@onPreviewKeyEvent true
                }
            }
            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            interaction++
            when (event.key) {
                Key.MediaPlay -> {
                    player.play()
                }

                Key.MediaPause -> {
                    player.pause()
                }

                Key.MediaPlayPause -> {
                    toggle()
                }

                Key.DirectionLeft,
                Key.DirectionRight,
                Key.DirectionUp,
                Key.DirectionDown,
                Key.DirectionCenter,
                Key.Enter,
                -> {
                    if (visible) return@onPreviewKeyEvent false
                }

                else -> {
                    return@onPreviewKeyEvent false
                }
            }
            visible = true
            true
        },
    ) {
        PlayerShell(
            dockVisible = visible,
            video = {
                player.Video()
                Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { visible = !visible } })
            },
            onTouchClose = back,
            overlay =
                if (visible) {
                    { LiveActions(record, guide) }
                } else {
                    null
                },
            dock = {
                LiveDock(title, channel, clock, ::toggle) { at ->
                    interaction++
                    player.seekLive(at)
                }
            },
        )
        if (!visible) {
            SkipOverlay(skips, {
                val length = clock.length
                val at = (aimed - clock.first).coerceIn(0, length)
                val behind = length - at
                SkipTimeline(
                    at,
                    length,
                    clock.playing,
                    emptyList(),
                    start = if (behind > LIVE_MS) "−${time(behind)}" else "",
                    end = "Live",
                )
            })
            Box(Modifier.fillMaxSize().focusRequester(hidden).focusable())
            LaunchedEffect(Unit) { hidden.requestFocus() }
        }
    }
}

@Composable
internal fun LiveActions(
    record: ButtonAction?,
    guide: () -> Unit,
) {
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 50.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (record != null) PlayerButton(record)
        PlayerButton(ButtonAction("Change channel", guide))
    }
}

@Composable
internal fun LiveDock(
    title: String?,
    channel: String,
    clock: LiveClock,
    toggle: () -> Unit,
    seek: (Long?) -> Unit,
) {
    val focus = remember { FocusRequester() }
    var preview by remember { mutableStateOf<Float?>(null) }
    val behind = (clock.edge ?: clock.position) - clock.position
    val position = preview?.let { ((1f - it) * clock.length).toLong() } ?: behind
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PlayerText(title ?: channel, Modifier.weight(1f), style = PlayerTheme.type.title, maxLines = 1)
            if (title != null) PlayerText(channel, style = PlayerTheme.type.label, maxLines = 1)
        }
        if (clock.length > 0) {
            Timeline(
                preview ?: clock.fraction,
                clock.fraction,
                clock.playing,
                emptyList(),
                toggle,
                modifier =
                    Modifier.onPreviewKeyEvent { event ->
                        val step =
                            when (event.key) {
                                Key.DirectionLeft -> -15_000
                                Key.DirectionRight -> 15_000
                                else -> return@onPreviewKeyEvent false
                            }
                        if (event.type == KeyEventType.KeyDown) {
                            val at = (clock.position + step).coerceAtLeast(clock.first)
                            seek(at.takeIf { it < checkNotNull(clock.edge) })
                        }
                        true
                    },
                onPick = { fraction, done ->
                    preview = if (done) null else fraction
                    if (done) seek((clock.first + (clock.length * fraction).toLong()).takeIf { fraction < .99f })
                },
                onCancelPick = { preview = null },
            )
        }
        FlowRow(
            itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PlayToggle(clock.playing, toggle, Modifier.focusRequester(focus))
            if (clock.length > 0) {
                val earlier = (clock.position - 15_000).coerceAtLeast(clock.first)
                PlayerButton(ButtonAction("−15 s", { seek(earlier) }))
            }
            if (!clock.playing || !clock.live || clock.edge == null) {
                PlayerButton(
                    ButtonAction("Go live", {
                        seek(null)
                        focus.requestFocus()
                    }),
                )
            }
            if (clock.edge != null) {
                val label = if (position > LIVE_MS) "−${time(position)}" else "Live"
                PlayerText(label, style = PlayerTheme.type.label, maxLines = 1)
            }
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}
