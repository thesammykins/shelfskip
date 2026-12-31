package com.sammykins.player.feature.player

import android.os.PowerManager
import android.util.Log
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import com.sammykins.player.core.designsystem.ArrowSkip
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ButtonGroup
import com.sammykins.player.core.designsystem.ChoiceRow
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.DialogPreview
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.Layout
import com.sammykins.player.core.designsystem.Level
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.LogoPlace
import com.sammykins.player.core.designsystem.MediaCard
import com.sammykins.player.core.designsystem.MediaProgress
import com.sammykins.player.core.designsystem.Panel
import com.sammykins.player.core.designsystem.PanelOver
import com.sammykins.player.core.designsystem.PanelShape
import com.sammykins.player.core.designsystem.PlayToggle
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerGestures
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerShell
import com.sammykins.player.core.designsystem.PlayerTabs
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PlayerToolbar
import com.sammykins.player.core.designsystem.PreviewLogos
import com.sammykins.player.core.designsystem.PreviewScene
import com.sammykins.player.core.designsystem.SCRUB_ACROSS_MS
import com.sammykins.player.core.designsystem.SceneProvider
import com.sammykins.player.core.designsystem.ScrubPreview
import com.sammykins.player.core.designsystem.SkipSignal
import com.sammykins.player.core.designsystem.SkipTimeline
import com.sammykins.player.core.designsystem.Timeline
import com.sammykins.player.core.designsystem.TitleName
import com.sammykins.player.core.designsystem.ToolbarButton
import com.sammykins.player.core.designsystem.dockPinned
import com.sammykins.player.core.designsystem.fadeInFocused
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.panelScroll
import com.sammykins.player.core.designsystem.popoverListWidth
import com.sammykins.player.core.designsystem.rememberHeadset
import com.sammykins.player.core.designsystem.rememberTitleLogo
import com.sammykins.player.core.designsystem.requestAnnouncedFocus
import com.sammykins.player.core.designsystem.scrubStep
import com.sammykins.player.core.designsystem.time
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.core.downloads.SavedChapter
import com.sammykins.player.jellyfin.canFindSubtitles
import com.sammykins.player.jellyfin.findSubtitles
import com.sammykins.player.jellyfin.skipMarkers
import com.sammykins.player.jellyfin.trickplaySheet
import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Chapter
import com.sammykins.player.model.ConversionRule
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.Marker
import com.sammykins.player.model.MarkerSkip
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.SkipLength
import com.sammykins.player.model.StereoLayout
import com.sammykins.player.model.StreamLimit
import com.sammykins.player.model.SubtitleProvider
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.Track
import com.sammykins.player.model.VideoFormat
import com.sammykins.player.playback.Incompatibility
import com.sammykins.player.playback.Original
import com.sammykins.player.playback.OriginalPlayback
import com.sammykins.player.playback.PictureFit
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.PlaybackState
import com.sammykins.player.playback.PlaybackState.Failed.Recovery
import com.sammykins.player.playback.PlaybackStats
import com.sammykins.player.playback.PlaybackTrack
import com.sammykins.player.playback.Projection
import com.sammykins.player.playback.ScreenStats
import com.sammykins.player.playback.SubtitleStyle
import com.sammykins.player.playback.SystemPlayback
import com.sammykins.player.playback.VideoDecoder
import com.sammykins.player.playback.incompatibleOriginal
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.time.TimeSource

private enum class Controls { Hidden, Dock, Audio, Subtitles, Options, Shelf }

/** A second window can control this route without owning a player or its surface. */
class PlaybackRemote {
    var projection by mutableStateOf<Projection?>(null)
    var current by mutableStateOf<Controls?>(null)
        internal set
    var inProgress by mutableStateOf(false)
        internal set

    class Controls internal constructor(
        val title: String,
        val fileKey: String,
        val size: Size,
        val stereo: StereoLayout?,
        val playing: Boolean,
        val thumbnail: String?,
        val remainingMs: () -> Long,
        val audioSessionId: () -> Int,
        val audioChannels: () -> Int,
        val sampleLight: ((Int, Int) -> Unit) -> Unit,
        val durationMs: Long,
        val seek: (Long) -> Unit,
        /** The viewer's skip lengths, which every skip control shares. */
        val skipBackMs: Long,
        val skipForwardMs: Long,
        val subtitles: () -> Unit,
        val audio: () -> Unit,
        val chapters: () -> Unit,
        val options: () -> Unit,
        val toggle: () -> Unit,
        val close: () -> Unit,
    )
}

private data class Countdown(
    val remaining: Int,
    val total: Int,
)

internal fun AccessibilityManager?.actionTimeout(millis: Long): Long =
    this
        ?.calculateRecommendedTimeoutMillis(
            millis,
            containsIcons = true,
            containsText = true,
            containsControls = true,
        )?.coerceAtLeast(millis) ?: millis

private fun AccessibilityManager?.autoplaySeconds(seconds: Int?): Int? {
    if (seconds == null) return null
    val timeout = actionTimeout(seconds * 1_000L)
    // Compose uses an infinite timeout when controls must stay until the viewer acts.
    return if (timeout == Long.MAX_VALUE) null else ((timeout + 999) / 1_000).toInt()
}

/** The dock control that takes focus when the dock appears. */
private enum class Target { Play, Timeline, Audio, Subtitles, Options, Chapters, Stats }

private fun List<Chapter>.at(ms: Long) = indexOfLast { it.startMs <= ms }

private fun List<Chapter>.name(index: Int) = getOrNull(index)?.let { it.name ?: "Chapter ${index + 1}" }

@Composable
fun PlayerRoute(
    original: Original,
    title: Title,
    startMs: Long,
    serverId: String,
    server: PlexServer?,
    partId: String,
    onExit: () -> Unit,
    modifier: Modifier = Modifier,
    output: PlaybackOutput = PlaybackOutput(),
    onOtherVersion: (() -> Unit)? = null,
    queue: PlayerQueue? = null,
    chapters: List<Chapter> = emptyList(),
    facts: List<String> = emptyList(),
    previews: Boolean = false,
    savedChapters: List<SavedChapter> = emptyList(),
    markers: List<Marker> = emptyList(),
    cues: PlaybackCues = PlaybackCues(),
    loadNext: (suspend () -> NextEpisode?)? = null,
    onNext: (NextEpisode) -> Unit = {},
    pip: PlayerPictureInPicture? = null,
    screenOff: ScreenOffPlayback? = null,
    keepsPlace: Boolean = true,
    streamPart: com.sammykins.player.model.MediaPart? = null,
    streamDetails: com.sammykins.player.model.TitleDetails? = null,
    downloadBytes: Long? = null,
    remote: PlaybackRemote? = null,
    jellyfin: com.sammykins.player.jellyfin.JellyfinPlayback? = null,
    cast: ((CastMedia) -> CastPlayback?)? = null,
    conversion: ConversionControls? = null,
    findSubtitles: Boolean = false,
    syncPlay: SyncPlayModel? = null,
    groupItem: com.sammykins.player.jellyfin.SyncPlayItem? = null,
) {
    val context = LocalContext.current
    val model =
        viewModel(
            key = "$serverId:${title.id}:$partId",
        ) {
            PlayerModel(
                context,
                original,
                startMs,
                serverId,
                title,
                server,
                if (syncPlay ==
                    null
                ) {
                    output
                } else {
                    output.copy(speed = com.sammykins.player.playback.PlaybackSpeed.Normal)
                },
                keepsPlace,
                streamPart,
                jellyfin,
                cast,
                streamDetails,
                conversion?.settings,
                remoteControlled = remote != null,
                syncPlay = syncPlay,
                findSubtitles = findSubtitles,
            )
        }
    val replacement = model.replacement
    val version =
        remember(replacement) {
            replacement?.details?.versions?.single {
                it.parts.singleOrNull() ==
                    replacement.part
            }
        }
    val title = replacement?.details?.title ?: title
    val markers =
        if (jellyfin == null) {
            version?.markers ?: markers
        } else {
            // Don't delay playback for optional markers or carry them over to a different cut.
            val part = replacement?.part ?: jellyfin.part
            var loaded by remember(jellyfin, part) { mutableStateOf(emptyList<Marker>()) }
            LaunchedEffect(jellyfin, part) {
                loaded =
                    withContext(Dispatchers.IO) {
                        jellyfin.server.skipMarkers(part, version?.chapters ?: chapters, title.durationMs)
                    }
            }
            loaded
        }
    val shelfChapters =
        version?.chapters ?: remember(original, chapters, savedChapters) {
            if (original is Original.Download) savedChapters.map { Chapter(it.startMs, it.name, null) } else chapters
        }
    val engine = model.engine
    val file = replacement?.part ?: jellyfin?.part
    val pictures =
        remember(jellyfin, file) {
            file?.trickplay?.let { layout ->
                jellyfin?.let { SeekPictures(layout) { sheet -> it.server.trickplaySheet(file, sheet) } }
            }
        }
    val provider = output.subtitleProvider
    val searches by produceState(if (jellyfin == null) keepsPlace else findSubtitles, jellyfin) {
        if (jellyfin != null && !value) {
            value = withContext(Dispatchers.IO) { runCatching(jellyfin.server::canFindSubtitles).getOrDefault(false) }
        }
    }
    val subtitleSearch =
        when {
            // Subtitle provider is a Plex setting. Jellyfin's own plugins decide where it looks.
            jellyfin != null -> {
                SubtitleSearch("Jellyfin", saves = false) { jellyfin.server.findSubtitles(file?.id ?: partId, it) }
            }

            server == null -> {
                null
            }

            provider == SubtitleProvider.Stremio -> {
                SubtitleSearch(provider.label, saves = false) { server.stremioSubtitles(title, it) }
            }

            else -> {
                SubtitleSearch("Plex", saves = true) { server.findSubtitles(title.id, it) }
            }
        }

    fun artwork(
        art: Artwork,
        width: Int,
        height: Int,
    ) = (server?.artworkUrl(art, width, height) ?: jellyfin?.server?.artworkUrl(art, width, height))?.toString()

    // A server gives no length for a file it hasn't analysed, so ask the file once it has loaded.
    fun lengthMs() = title.durationMs.takeIf { it > 0 } ?: engine.durationMs
    val state by model.state.collectAsState()
    val sender = model.cast
    val casting = sender?.state
    val local = casting == null || casting == CastState.Local
    val mobileBack = if (touch() && remote == null && !rememberHeadset()) remember(engine) { MobileBack() } else null
    var controls by remember(engine) {
        mutableStateOf(if (model.choosingSubtitles) Controls.Subtitles else Controls.Hidden)
    }
    var showStats by remember(engine) { mutableStateOf(false) }
    var position by remember(engine) { mutableLongStateOf(startMs) }
    var tracks by remember(engine) { mutableStateOf(emptyList<PlaybackTrack>()) }
    val reconnecting by engine.reconnecting.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val window by lifecycle.currentStateFlow.collectAsState()
    val visible = window.isAtLeast(Lifecycle.State.STARTED)
    if (syncPlay != null && groupItem != null) {
        LaunchedEffect(syncPlay, groupItem, engine, visible) {
            if (visible) syncPlay.follow(groupItem, engine)
        }
    }
    val rest by rememberUpdatedState(queue)
    SideEffect { engine.rewindMs = if (syncPlay == null) cues.rewind.seconds * 1_000L else 0L }
    val exit by rememberUpdatedState(onExit)
    var leaving by remember(engine) { mutableStateOf(false) }
    val videoOnly = pip?.videoOnly == true
    val offer = model.conversionOffer
    if (local && !videoOnly && !leaving) {
        if (offer != null && conversion != null) {
            PlayerDialog(onDismissRequest = { model.answerConversion(offer, null, conversion.save) }) {
                ConversionQuestion(offer.reason.rule, offer.reason.description, model.provider) {
                    model.answerConversion(offer, it, conversion.save)
                }
            }
        } else if (visible && model.askOnReturn && !model.touchLocked && screenOff != null &&
            screenOff.enabled == null
        ) {
            val answer = { enabled: Boolean -> model.answerScreenOff(enabled, screenOff.save) }
            PlayerDialog(onDismissRequest = { answer(false) }) { ScreenOffQuestion(answer) }
        } else {
            SeriesAudioPrompt(engine)
        }
    }

    val exitScope = androidx.compose.runtime.rememberCoroutineScope()

    fun leave(action: () -> Unit) {
        if (leaving) return
        leaving = true
        // A late focus gain must not restart this title while navigation fades it out.
        engine.stopLocal()
        pip?.departing()
        if (jellyfin == null) {
            action()
        } else {
            exitScope.launch {
                kotlinx.coroutines.withTimeoutOrNull(1500) { model.finishJellyfin() }
                action()
            }
        }
    }
    val dismiss = {
        leave {
            model.saveFinalPosition()
            exit()
        }
    }
    if (remote != null) {
        val size = engine.pictureSize
        val stereo = engine.stereoLayout
        DisposableEffect(remote, engine, state, title, replacement, leaving, size, stereo, cues) {
            if (state == PlaybackState.Playing) remote.inProgress = true
            if (state == PlaybackState.Ended || state is PlaybackState.Failed) remote.inProgress = false
            if (!leaving && (state == PlaybackState.Playing || state == PlaybackState.Paused)) {
                val art = title.still ?: title.backdrop ?: title.poster
                remote.current =
                    PlaybackRemote.Controls(
                        title.name,
                        "$serverId:${title.id}:${replacement?.part?.id ?: partId}",
                        size,
                        stereo,
                        state == PlaybackState.Playing,
                        thumbnail =
                            savedChapters.firstNotNullOfOrNull { it.thumbnail?.absolutePath }
                                ?: art?.let { artwork(it, 224, 126) },
                        remainingMs = { (lengthMs() ?: 0) - engine.positionMs },
                        audioSessionId = { engine.audioSessionId },
                        audioChannels = { engine.audioChannels },
                        sampleLight = engine::sampleLight,
                        durationMs = lengthMs() ?: 0,
                        seek = { model.seekFromOutside(it.coerceIn(0, lengthMs() ?: Long.MAX_VALUE)) },
                        skipBackMs = cues.skipMs(forward = false),
                        skipForwardMs = cues.skipMs(forward = true),
                        subtitles = { controls = Controls.Subtitles },
                        audio = { controls = Controls.Audio },
                        chapters = { controls = Controls.Shelf },
                        options = { controls = Controls.Options },
                        toggle = {
                            if (engine.state.value == PlaybackState.Playing) {
                                engine.pause()
                            } else if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                                engine.play()
                            }
                        },
                        close = dismiss,
                    )
            }
            onDispose { remote.current = null }
        }
    }
    DisposableEffect(engine, pip, cues) {
        val detach =
            pip?.attach(dismiss = dismiss, cues) { command ->
                LastInput.note()
                if (!leaving && model.cast?.state.let { it == null || it == CastState.Local }) {
                    when (command) {
                        PlayerPictureInPicture.Action.Play -> {
                            engine.play()
                        }

                        PlayerPictureInPicture.Action.Pause -> {
                            engine.pause()
                        }

                        PlayerPictureInPicture.Action.Back -> {
                            model.seekFromOutside((engine.positionMs - cues.skipMs(forward = false)).coerceAtLeast(0))
                        }

                        PlayerPictureInPicture.Action.Forward -> {
                            val to = engine.positionMs + cues.skipMs(forward = true)
                            model.seekFromOutside(to.coerceAtMost(lengthMs() ?: Long.MAX_VALUE))
                        }
                    }
                }
            }
        onDispose { detach?.invoke() }
    }
    LaunchedEffect(engine, pip, local) {
        pip?.let { window ->
            if (local) {
                model.state.collect { if (!leaving) window.updateState(it) }
            } else {
                window.updateState(PlaybackState.Loading)
            }
        }
    }
    val activity = LocalActivity.current
    val levels =
        remember(activity, mobileBack != null, cues.swipeLevels) {
            activity?.takeIf { mobileBack != null && cues.swipeLevels }?.let(::ScreenLevels)
        }
    val canListen = touch() && remote == null && screenOff != null
    val preference by rememberUpdatedState(screenOff)
    DisposableEffect(engine, lifecycle, pip, remote, canListen, activity) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_START && !leaving && remote == null) model.startWindow()
                if (event == Lifecycle.Event.ON_STOP && !leaving) {
                    val rebuilding = activity?.isChangingConfigurations == true
                    val asleep =
                        canListen && activity != null && !activity.isFinishing && !rebuilding &&
                            !activity.getSystemService(PowerManager::class.java).isInteractive
                    model.stopWindow(pip?.ownsPlaybackOnStop == true, asleep, preference?.enabled, rebuilding)
                }
            }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    if (activity != null && remote == null && syncPlay == null) {
        LaunchedEffect(activity, lifecycle, engine, title, pip, cues) {
            fun enabled() =
                !leaving && !activity.isFinishing && model.controlsLocal() &&
                    (
                        lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || pip?.ownsPlaybackOnStop == true ||
                            model.listening
                    )

            // A dismissed PiP window may never draw another frame. Don't wait for recomposition to unbind.
            combine(lifecycle.currentStateFlow, model.state, snapshotFlow { leaving to model.cast?.state }) { _, _, _ ->
                enabled()
            }.distinctUntilChanged().collectLatest { active ->
                if (active) {
                    // Asked once for each command, such as Pause from a headset or an assistant.
                    val accepts = { enabled().also { if (it) LastInput.note() } }
                    SystemPlayback(activity, engine, title, cues, accepts, model::seekFromOutside, dismiss).use {
                        awaitCancellation()
                    }
                }
            }
        }
    }
    var next by remember(engine) { mutableStateOf<NextEpisode?>(null) }
    var findingNext by remember(engine) { mutableStateOf(loadNext != null) }
    var cue by remember(engine, markers) { mutableStateOf<Cue?>(null) }
    var dismissedSkip by remember(engine, markers) { mutableStateOf<Marker?>(null) }
    val playing = state == PlaybackState.Playing
    val ended = state == PlaybackState.Ended
    val sleepTimer by model.sleepTimer.collectAsState()
    val accessibility = LocalAccessibilityManager.current
    val autoplay =
        remember(accessibility, cues.autoplay) {
            accessibility.autoplaySeconds(cues.autoplay.seconds)
        }.takeIf { sleepTimer == SleepTimer.Off && !model.finalCreditsSkipped }
    // The queue finished this title with nobody using the device, so it waits here for an answer.
    var queueWaits by remember(engine) { mutableStateOf(false) }
    val upNext = !leaving && controls == Controls.Hidden && visible && !videoOnly && (cue is Cue.UpNext || ended)
    val asking = queueWaits || remember(engine, upNext) { upNext && cues.stillWatching.asks(LastInput.idleMs) }
    val seconds = autoplay.takeUnless { asking }
    var countdown by remember(engine, seconds) {
        mutableStateOf(
            seconds?.let {
                val remaining = model.countdownRemainingMs ?: (it * 1_000L)
                Countdown(((remaining + 999) / 1_000).toInt(), it)
            },
        )
    }
    val load by rememberUpdatedState(loadNext)
    val handOver by rememberUpdatedState(onNext)
    val playNext = { episode: NextEpisode -> leave { handOver(episode) } }
    // Looked up once the film plays, so it never competes with playback start.
    LaunchedEffect(engine) {
        val loader = load ?: return@LaunchedEffect
        model.state.first { it == PlaybackState.Playing || it == PlaybackState.Ended }
        next =
            try {
                loader()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("Player", "Couldn't find the next episode", e)
                null
            }
        findingNext = false
    }
    // Reads the position twice a second while playing; state changes only when a cue changes.
    val offerNext = next != null && !model.nextCancelled
    LaunchedEffect(engine, playing, markers, cues, offerNext, seconds) {
        while (playing) {
            val ms = engine.positionMs
            if (ms < model.countdownFromMs - 1_000) {
                model.countdownRemainingMs = null
                countdown = seconds?.let { Countdown(it, it) }
            }
            if (markers.isEmpty()) return@LaunchedEffect
            val automatic =
                markers.firstOrNull {
                    syncPlay == null && it.isActive(ms, title.durationMs) &&
                        cues.skipMode(it) == MarkerSkip.Automatic && it !in model.skippedMarkers
                }
            if (automatic != null) {
                model.skippedMarkers += automatic
                if (automatic is Marker.Credits && (automatic.final || automatic.endMs >= title.durationMs)) {
                    model.finalCreditsSkipped = true
                }
                cue = null
                engine.seekTo(automatic.endMs.coerceAtMost(title.durationMs))
            } else {
                cue = cueAt(ms, markers, title.durationMs, cues, offerNext)
                dismissedSkip?.let { if (ms !in it.startMs..<it.endMs) dismissedSkip = null }
            }
            delay(500)
        }
    }
    // Nothing above rereads the position while paused.
    LaunchedEffect(model.outsideSeeks) {
        if (model.outsideSeeks == 0) return@LaunchedEffect
        position = engine.positionMs
        cue = cueAt(position, markers, title.durationMs, cues, offerNext)
    }
    val shownCue =
        when {
            !visible || videoOnly || controls != Controls.Hidden || leaving -> null
            ended -> if (offerNext || queueWaits) Cue.UpNext() else null
            cue is Cue.UpNext -> cue.takeIf { offerNext }
            else -> cue.takeUnless { it is Cue.Skip && it.marker == dismissedSkip }
        }
    val tickingSeconds = seconds.takeIf { shownCue is Cue.UpNext && !model.touchLocked && local && (playing || ended) }
    LaunchedEffect(engine, tickingSeconds, next) {
        if (tickingSeconds == null) return@LaunchedEffect
        val episode = next ?: return@LaunchedEffect
        if (model.countdownRemainingMs == null) model.countdownFromMs = engine.positionMs
        val remaining = model.countdownRemainingMs ?: (tickingSeconds * 1_000L)
        val started = TimeSource.Monotonic.markNow()
        try {
            while (true) {
                val left = remaining - started.elapsedNow().inWholeMilliseconds
                if (left <= 0) break
                countdown = Countdown(((left + 999) / 1_000).toInt(), tickingSeconds)
                delay((left - 1) % 1_000 + 1)
            }
            // The engine or timer can change just before Compose cancels this effect.
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
                pip?.videoOnly == true || controls != Controls.Hidden || model.nextCancelled ||
                model.touchLocked || model.finalCreditsSkipped || model.sleepTimer.value != SleepTimer.Off
            ) {
                return@LaunchedEffect
            }
            when (model.state.value) {
                PlaybackState.Ended -> {
                    playNext(episode)
                }

                PlaybackState.Playing -> {
                    if (cueAt(engine.positionMs, markers, title.durationMs, cues, true) is Cue.UpNext) playNext(episode)
                }

                else -> {
                    return@LaunchedEffect
                }
            }
        } finally {
            model.countdownRemainingMs = (remaining - started.elapsedNow().inWholeMilliseconds).coerceAtLeast(1)
        }
    }
    val pinned = dockPinned()
    // Keep the PiP window on the film instead of replacing it with Details or an autoplay transition.
    LaunchedEffect(ended, findingNext, offerNext, videoOnly, visible) {
        if (!ended) queueWaits = false
        if (syncPlay != null || !ended || findingNext || leaving || videoOnly || !visible) return@LaunchedEffect
        val follow = rest?.takeIf { !model.finalCreditsSkipped && model.sleepTimer.value == SleepTimer.Off }
        when {
            offerNext -> {
                controls = Controls.Hidden
            }

            follow != null && follow.next.isNotEmpty() && cues.stillWatching.asks(LastInput.idleMs) -> {
                queueWaits = true
                controls = Controls.Hidden
            }

            else -> {
                leave { if (follow != null) follow.play(null) else exit() }
            }
        }
    }
    LaunchedEffect(state) {
        // A trailer that won't play never keeps the film waiting.
        val unplayable = state is PlaybackState.Failed || state.incompatibleOriginal != null
        if (unplayable && markers.any { it is Marker.Trailer }) leave { rest?.play(null) }
        // An Up Next card can outlive the file, so record the finish without waiting for Back.
        if ((state == PlaybackState.Paused || state == PlaybackState.Ended) &&
            !leaving
        ) {
            model.bookmark(model.positionMs)
        }
    }
    if (sender != null && casting is CastState.Remote) {
        CastRemote(sender, casting, title.name, title.durationMs, cues, modifier)
        return
    }
    val onCast = if (sender != null && !videoOnly && !model.switching) castPicker(sender, model::prepareCast) else null
    LaunchedEffect(controls, pinned, videoOnly) {
        if (videoOnly) return@LaunchedEffect
        if (controls != Controls.Hidden || pinned) {
            while (true) {
                position = engine.positionMs
                tracks = engine.tracks
                delay(350)
            }
        }
    }
    var panelLeft by remember(engine) { mutableIntStateOf(Int.MAX_VALUE) }
    val subtitleRight by rememberUpdatedState(
        if (!videoOnly && controls == Controls.Options) panelLeft else Int.MAX_VALUE,
    )
    val video: @Composable () -> Unit =
        remember(engine, pip, remote) {
            {
                engine.Video(
                    onFrame = pip?.let { it::updateFrame },
                    subtitleRight = subtitleRight,
                    projection = remote?.projection,
                )
            }
        }
    Box(
        modifier.onPreviewKeyEvent { event ->
            if (leaving || videoOnly || !local ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) {
                return@onPreviewKeyEvent false
            }
            val key = event.key
            if (key != Key.MediaPause && key != Key.MediaPlay &&
                key != Key.MediaPlayPause
            ) {
                return@onPreviewKeyEvent false
            }
            if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                mobileBack?.cancel()
                when (key) {
                    Key.MediaPause -> {
                        model.play(false)
                    }

                    Key.MediaPlay -> {
                        if (engine.state.value == PlaybackState.Paused) model.play(true)
                    }

                    Key.MediaPlayPause -> {
                        model.play(engine.state.value == PlaybackState.Paused)
                    }
                }
            }
            true
        },
    ) {
        PlayerScreen(
            state = state,
            reconnecting = reconnecting,
            controls = controls,
            qualityNotice = model.qualityNotice,
            conversionPending = offer != null || model.savingConsent || model.switching,
            conversionFailure =
                when {
                    state.incompatibleOriginal == null -> null
                    model.consentSaveFailed -> "Couldn’t save your choice. Original is still selected."
                    model.switchFailed -> "Couldn’t start the converted stream."
                    else -> model.conversionBlock()
                },
            showStats = showStats,
            toggleStats = { showStats = !showStats },
            stats = {
                val sample by engine.stats.collectAsStateWithLifecycle(initialValue = null)
                sample?.let {
                    StatsPanel(
                        it,
                        engine.subtitleStyle.position == SubtitleStyle.Position.Top,
                        replacement?.part?.size ?: streamPart?.size ?: downloadBytes,
                        title.durationMs,
                    )
                }
            },
            title = if (title.durationMs > 0) title else title.copy(durationMs = lengthMs() ?: 0),
            logo = title.logo?.let { artwork(it, 720, 224) },
            position = position,
            rate = engine.speed.rate,
            tracks = tracks,
            searching = model.choosingSubtitles,
            lookup =
                if (searches) {
                    { back ->
                        key(engine, title.id) {
                            SubtitleLookup(
                                title,
                                subtitleSearch,
                                provider.takeIf { it.browser && jellyfin == null },
                                model.subtitleLanguage,
                                { if (model.choosingSubtitles) leave(exit) else back() },
                            ) { source ->
                                engine.applySubtitle(source)
                                tracks = engine.tracks
                                if (model.choosingSubtitles) {
                                    controls = Controls.Hidden
                                    model.playWithSubtitles()
                                }
                            }
                        }
                    }
                } else {
                    null
                },
            options = { close ->
                Box(Modifier.onGloballyPositioned { panelLeft = it.positionInWindow().x.toInt() }) {
                    OptionsRoute(
                        model,
                        tracks,
                        title.kind is TitleKind.Episode,
                        mobileBack != null,
                        close,
                        grouped =
                            syncPlay != null,
                    )
                }
            },
            chapters = shelfChapters,
            facts = remember(replacement, facts) { replacement?.let { it.details.facts(it.part) } ?: facts },
            videoOnly = videoOnly,
            onSwipeDown = pip?.let { it::enter },
            onPictureInPicture =
                pip
                    ?.takeIf { state == PlaybackState.Playing || state == PlaybackState.Paused }
                    ?.let { it::enter },
            onPinch = { apart -> engine.pictureFit = if (apart) PictureFit.Fill else PictureFit.Fit },
            onLevel = levels?.let { it::change },
            mobileBack = mobileBack,
            show = {
                if (it != Controls.Hidden) mobileBack?.cancel()
                if (model.choosingSubtitles) leave(exit) else controls = it
            },
            toggle = {
                mobileBack?.cancel()
                model.play(state != PlaybackState.Playing)
            },
            seek = {
                mobileBack?.cancel()
                model.seek(it)
                position = it
                // Nothing rereads the position while paused, so choose the button for the new place here.
                cue = cueAt(it, markers, title.durationMs, cues, offerNext)
            },
            now = { engine.positionMs },
            // The sheet stays open, so the change can be heard or seen before closing it.
            select = {
                if (it == null) engine.subtitlesOff() else engine.select(it)
                tracks = engine.tracks
            },
            exit = { if (syncPlay != null) exit() else leave(exit) },
            retry = engine::retryOriginal,
            otherVersion = onOtherVersion?.let { version -> { leave(version) } },
            // Without preview frames on the server, scrubbing shows only the chapter.
            frame =
                server?.takeIf { replacement?.part?.previews ?: previews }?.let { server ->
                    { ms ->
                        AsyncImage(
                            server.frameUrl(replacement?.part?.id ?: partId, ms / 2000 * 2000).toString(),
                            null,
                            Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit,
                        )
                    }
                } ?: pictures?.let { { ms -> SeekPicture(it, ms) } },
            chapterImage = { index, chapter ->
                val image: Any? =
                    if (original is Original.Download) {
                        savedChapters[index].thumbnail
                    } else {
                        chapter.image?.let { artwork(it, 336, 189) }
                    }
                if (image != null) {
                    AsyncImage(
                        image,
                        null,
                        Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
            },
            cue = shownCue,
            cues = cues,
            asking = asking && shownCue is Cue.UpNext && (autoplay != null || queueWaits),
            touchLocked = model.touchLocked,
            onCast = onCast.takeIf { state == PlaybackState.Playing || state == PlaybackState.Paused },
            onTouchLockChange = { model.touchLocked = it },
            next = if (queueWaits) queue?.next?.firstOrNull() else next?.title,
            queue = queue?.next.orEmpty(),
            pick = { title -> if (syncPlay != null) queue?.play(title) else leave { queue?.play(title) } },
            countdown = countdown,
            skip = {
                model.seek(it.endMs)
                position = it.endMs
                cue = cueAt(it.endMs, markers, title.durationMs, cues, offerNext)
            },
            playNext = {
                if (queueWaits) {
                    leave { queue?.play(null) }
                } else if (!model.nextCancelled) {
                    next?.let(playNext)
                }
            },
            dismissCue = {
                when (val shown = shownCue) {
                    is Cue.UpNext -> if (queueWaits) leave(exit) else model.nextCancelled = true
                    is Cue.Skip -> dismissedSkip = shown.marker
                    null -> Unit
                }
            },
            still =
                if (server != null || jellyfin != null) {
                    { still ->
                        AsyncImage(
                            artwork(still, 448, 252),
                            null,
                            Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                } else {
                    null
                },
            video = video,
        )
    }
}

/** The titles after this one in a collection or playlist. [play] opens one of them, or the first for null. */
class PlayerQueue(
    val next: List<Title>,
    val play: (Title?) -> Unit,
)

/** The episode after this one, ready to play: [titleId] and [partId] to open, from [startMs]. */
class NextEpisode(
    val title: Title,
    val titleId: String,
    val partId: String,
    val startMs: Long,
)

@Composable
private fun PlayerScreen(
    state: PlaybackState,
    reconnecting: Boolean,
    controls: Controls,
    showStats: Boolean,
    toggleStats: () -> Unit,
    stats: @Composable () -> Unit,
    title: Title,
    position: Long,
    tracks: List<PlaybackTrack>,
    chapters: List<Chapter>,
    facts: List<String>,
    show: (Controls) -> Unit,
    toggle: () -> Unit,
    seek: (Long) -> Unit,
    select: (PlaybackTrack?) -> Unit,
    exit: () -> Unit,
    retry: () -> Unit,
    otherVersion: (() -> Unit)?,
    options: @Composable (() -> Unit) -> Unit,
    lookup: (@Composable (() -> Unit) -> Unit)?,
    searching: Boolean = false,
    now: () -> Long = { position },
    rate: Float = 1f,
    frame: (@Composable (Long) -> Unit)? = null,
    chapterImage: @Composable (Int, Chapter) -> Unit = { _, _ -> },
    initialPreview: Long? = null,
    initialTab: Int = 0,
    cue: Cue? = null,
    cues: PlaybackCues = PlaybackCues(),
    asking: Boolean = false,
    next: Title? = null,
    queue: List<Title> = emptyList(),
    pick: (Title) -> Unit = {},
    countdown: Countdown? = null,
    skip: (Marker) -> Unit = {},
    playNext: () -> Unit = {},
    dismissCue: () -> Unit = {},
    still: (@Composable (Artwork) -> Unit)? = null,
    videoOnly: Boolean = false,
    onSwipeDown: (() -> Unit)? = null,
    onPictureInPicture: (() -> Unit)? = null,
    onPinch: ((Boolean) -> Unit)? = null,
    onLevel: ((Level, Float) -> Float?)? = null,
    mobileBack: MobileBack? = null,
    touchLocked: Boolean = false,
    onTouchLockChange: (Boolean) -> Unit = {},
    onCast: (() -> Unit)? = null,
    qualityNotice: QualityNotice? = null,
    conversionPending: Boolean = false,
    conversionFailure: String? = null,
    /** The URL of the title's logo, or its show's. */
    logo: String? = null,
    video: @Composable () -> Unit,
) {
    val episode = title.kind as? TitleKind.Episode
    val series = episode?.show?.takeIf(String::isNotBlank)
    val name = series ?: title.name
    // Loaded while the controls are hidden, so it is there when they show.
    val titleLogo = rememberTitleLogo(name, logo.takeIf { episode == null || series != null }, LogoPlace.Player)
    val terminal = state is PlaybackState.Failed || state == PlaybackState.CannotShowHdrCorrectly
    val playing = state == PlaybackState.Playing
    val duration = title.durationMs.coerceAtLeast(1)
    // While the length is unknown, a skip still moves from where the film is.
    val end = title.durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
    var preview by remember { mutableStateOf(initialPreview) }
    var scrubFrom by remember { mutableStateOf<Long?>(null) }
    var gestureKey by remember { mutableIntStateOf(0) }
    var target by remember { mutableStateOf(if (initialPreview != null) Target.Timeline else Target.Play) }
    var touched by remember { mutableIntStateOf(0) }
    var timelineFocused by remember { mutableStateOf(false) }
    val focus = remember(controls, terminal) { FocusRequester() }
    val targets = remember { Target.entries.associateWith { FocusRequester() } }
    val currentPosition by rememberUpdatedState(position)
    val dock = { to: Target ->
        // Tapping a track or opening it with a remote shortcut doesn't focus the button first.
        target =
            when (controls) {
                Controls.Audio -> Target.Audio
                Controls.Subtitles -> Target.Subtitles
                else -> to
            }
        show(Controls.Dock)
    }

    // A pending tap or drag mustn't reopen the dock or seek when the finger lifts after Back.
    fun cancelGesture() {
        preview = null
        scrubFrom = null
        gestureKey++
    }

    val skips = remember { SkipSignal() }
    val skipBy = { forward: Boolean ->
        if (!terminal) {
            val length = cues.skipMs(forward)
            seek((now() + if (forward) length else -length).coerceIn(0, end))
            skips.show(forward, length)
            // Keep the dock up while the viewer is still using it.
            touched++
        }
    }

    val latestSeek by rememberUpdatedState(seek)
    val latestNow by rememberUpdatedState(now)
    val arrows = remember { ArrowSkip({ latestNow() }, { latestSeek(it) }) }
    var aimed by remember { mutableLongStateOf(position) }

    // Only while the dock is hidden; the up-next card waits for its episode.
    val shownCue =
        cue.takeIf {
            !terminal && controls == Controls.Hidden &&
                (it !is Cue.UpNext || next != null)
        }
    // The up-next card needs the space the skipped amount and its timeline use.
    val upNext = shownCue is Cue.UpNext
    LaunchedEffect(upNext) { if (upNext) skips.clear() }
    val headsetBack = touch() && mobileBack == null
    val confirmExit =
        mobileBack != null && !videoOnly && !terminal && preview == null &&
            (controls == Controls.Dock || controls == Controls.Hidden) &&
            (touchLocked || (!showStats && shownCue == null))
    mobileBack?.Handle(confirmExit, {
        cancelGesture()
        show(Controls.Hidden)
    }, exit)
    BackHandler(enabled = !videoOnly && !confirmExit) {
        when {
            terminal -> exit()
            showStats && controls == Controls.Hidden && !touchLocked -> toggleStats()
            showStats && controls == Controls.Dock && preview == null -> show(Controls.Hidden)
            controls == Controls.Shelf -> dock(target)
            headsetBack -> exit()
            shownCue != null -> dismissCue()
            controls == Controls.Hidden -> exit()
            controls == Controls.Dock && preview != null -> cancelGesture()
            controls == Controls.Dock -> show(Controls.Hidden)
            else -> dock(target)
        }
    }
    // Honour the system's time-to-take-action setting for the transient playback controls.
    val accessibility = LocalAccessibilityManager.current
    val currentShow by rememberUpdatedState(show)
    val hideAfter = cues.hideControls.seconds
    LaunchedEffect(controls, touched, playing, preview, videoOnly, accessibility, hideAfter) {
        if (hideAfter != null && !videoOnly && controls == Controls.Dock && playing && preview == null) {
            delay(accessibility.actionTimeout(hideAfter * 1_000L))
            currentShow(Controls.Hidden)
        }
    }
    Box(
        Modifier.fillMaxSize().onPreviewKeyEvent {
            if (videoOnly) return@onPreviewKeyEvent false
            if (it.key != Key.Back && it.key != Key.Escape) mobileBack?.cancel()
            touched++
            if (touchLocked || terminal || controls != Controls.Hidden) return@onPreviewKeyEvent false
            if (shownCue is Cue.UpNext) return@onPreviewKeyEvent false
            val key = it.key
            val down = it.type == KeyEventType.KeyDown
            when (key) {
                // Left or Right skips without opening the dock.
                Key.DirectionLeft, Key.DirectionRight -> {
                    if (down) {
                        val forward = key == Key.DirectionRight
                        val repeats = it.nativeKeyEvent.repeatCount
                        val (from, to) = arrows.press(forward, repeats, 0..end, cues.skipMs(forward))
                        aimed = to
                        skips.show(forward, abs(to - from))
                    } else {
                        arrows.release()
                    }
                }

                // A shown skip button takes OK itself.
                Key.DirectionCenter, Key.Enter -> {
                    if (shownCue != null) return@onPreviewKeyEvent false
                    if (!down) dock(Target.Play)
                }

                // On release, so the press does not reach the control that takes focus.
                Key.DirectionUp -> {
                    if (!down) dock(Target.Play)
                }

                Key.DirectionDown -> {
                    if (!down) show(Controls.Shelf)
                }

                else -> {
                    return@onPreviewKeyEvent false
                }
            }
            true
        },
        contentAlignment = Alignment.Center,
    ) {
        val sheet: (@Composable () -> Unit)? =
            if (!terminal && controls == Controls.Options) {
                { options { dock(Target.Options) } }
            } else if (!terminal && (controls == Controls.Audio || controls == Controls.Subtitles)) {
                {
                    TrackSheet(
                        tracks,
                        if (controls == Controls.Audio) TrackKind.Audio else TrackKind.Subtitles,
                        select,
                        lookup = lookup,
                        searching = searching,
                        mobile = mobileBack != null,
                    ) {
                        dock(target)
                    }
                }
            } else {
                null
            }
        val shown = preview ?: position
        val chapter = chapters.at(shown)
        // Why playback stopped and what to do about it, over the film and clear of a tabletop's dock.
        val notice: (@Composable () -> Unit)? =
            if (terminal && !conversionPending) {
                {
                    Panel(over = PanelOver.Video, shape = PanelShape.Floating) {
                        Column(
                            Modifier.panelScroll().padding(24.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            val incompatibility = state.incompatibleOriginal
                            val failure = state as? PlaybackState.Failed
                            val stoppedAt = remember(state) { now() }
                            val action =
                                when {
                                    failure?.recovery == Recovery.RetryOriginal -> {
                                        ButtonAction("Retry original", retry, PlayerIcons.Refresh, primary = true)
                                    }

                                    incompatibility != null || failure?.recovery == Recovery.ChooseVersion ||
                                        failure?.recovery == Recovery.MissingOriginal -> {
                                        otherVersion?.let { ButtonAction("Play another version", it, primary = true) }
                                    }

                                    else -> {
                                        null
                                    }
                                }
                            PlayerText(
                                incompatibility?.description ?: when {
                                    failure?.recovery == Recovery.RetryOriginal -> "Lost connection to the server"
                                    failure?.recovery == Recovery.MissingOriginal -> "Plex can’t find this file"
                                    failure?.recovery == Recovery.ChooseVersion -> "This version couldn’t be decoded"
                                    else -> "Playback failed: ${failure?.reason}"
                                },
                                style = PlayerTheme.type.headline,
                            )
                            if (conversionFailure != null) PlayerText(conversionFailure)
                            if (stoppedAt > 0) {
                                PlayerText("${title.name} · ${time(stoppedAt)}", style = PlayerTheme.type.title)
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (action != null) PlayerButton(action, Modifier.focusRequester(focus))
                                PlayerButton(
                                    ButtonAction("Go back", exit),
                                    if (action == null) Modifier.focusRequester(focus) else Modifier,
                                )
                            }
                        }
                    }
                }
            } else {
                null
            }
        PlayerShell(
            dockVisible = !terminal && (controls == Controls.Dock || controls == Controls.Shelf),
            overlay =
                when {
                    videoOnly || terminal -> null
                    qualityNotice != null && sheet == null -> ({ QualityMessage(qualityNotice) })
                    showStats && controls == Controls.Hidden && !touchLocked -> stats
                    mobileBack != null -> ({ mobileBack.Overlay(touchLocked) })
                    else -> null
                },
            video = video,
            videoOnly = videoOnly,
            sheet = sheet,
            notice = notice,
            onTouchClose = exit,
            onCast = onCast,
            onPictureInPicture = onPictureInPicture,
            keepAwake = !asking,
            skipTimeline = {
                SkipTimeline(aimed, title.durationMs, playing, chapters.drop(1).map { it.startMs.toFloat() / duration })
            },
            hiddenControls =
                if (!videoOnly && !terminal && controls == Controls.Hidden) {
                    {
                        Box(
                            Modifier.fillMaxSize().focusRequester(focus).focusable().semantics {
                                if (!touchLocked) {
                                    contentDescription = "Show playback controls"
                                    onClick {
                                        dock(Target.Play)
                                        true
                                    }
                                }
                            },
                        )
                    }
                } else {
                    null
                },
            touchLocked = touchLocked && !terminal,
            onTouchLockChange = { locked ->
                mobileBack?.cancel()
                cancelGesture()
                onTouchLockChange(locked)
                show(if (locked) Controls.Hidden else Controls.Dock)
            },
            gestures =
                PlayerGestures(
                    onSwipeDown = onSwipeDown.takeIf { sheet == null },
                    onLevel = onLevel,
                    onPinch = onPinch,
                    gestureKey = gestureKey,
                    skips = skips,
                    onTapRelease = { mobileBack?.cancel() },
                    onTap = {
                        if (!terminal) show(if (controls == Controls.Hidden) Controls.Dock else Controls.Hidden)
                    },
                    onSkip = skipBy,
                    onScrub = { fraction ->
                        if (!terminal) {
                            val from = scrubFrom ?: now().also { scrubFrom = it }
                            preview = (from + (fraction * SCRUB_ACROSS_MS).toLong()).coerceIn(0, end)
                            if (controls == Controls.Hidden) show(Controls.Dock)
                        }
                    },
                    onScrubEnd = { commit ->
                        if (commit) preview?.let(seek)
                        preview = null
                        scrubFrom = null
                    },
                ),
            corner = {
                // Keeps the last cue while it fades out.
                var last by remember { mutableStateOf(shownCue) }
                if (shownCue != null) last = shownCue
                AnimatedVisibility(
                    shownCue != null,
                    enter = fadeInFocused() + slideInHorizontally(PlayerTheme.defaultSpatial()) { it / 3 },
                    exit = fadeOut(PlayerTheme.effects()),
                ) {
                    when (val showing = last) {
                        is Cue.Skip -> {
                            SkipButton(showing.marker) { skip(showing.marker) }
                        }

                        is Cue.UpNext -> {
                            if (next != null) {
                                UpNextCard(
                                    next,
                                    countdown,
                                    asking,
                                    still,
                                    playNext,
                                    dismissCue,
                                    showing.skipCredits?.let { { skip(it) } },
                                    onUp = { dock(Target.Play) },
                                    onDown = { show(Controls.Shelf) },
                                )
                            }
                        }

                        null -> {}
                    }
                }
            },
            dock = {
                val browsing = controls == Controls.Shelf
                // TV can focus the timeline as the sheet leaves, before the toolbar is measured.
                val restore = remember(controls) { target }
                Column(if (browsing && touch()) Modifier.panelScroll() else Modifier) {
                    if (!browsing) {
                        val header by animateFloatAsState(
                            if (preview ==
                                null
                            ) {
                                1f
                            } else {
                                0f
                            },
                            PlayerTheme.effects(),
                            label = "header",
                        )
                        val heading =
                            @Composable {
                                TitleName(titleLogo, Modifier.padding(end = 12.dp)) {
                                    PlayerText(name, style = PlayerTheme.type.headline, maxLines = 1)
                                }
                            }
                        Column(Modifier.alpha(header), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            // A short window has no room for a second row under the close button.
                            val row = !touch() || LocalWindowInfo.current.containerDpSize.height >= 360.dp
                            if (series != null && row) heading()
                            FlowRow(itemVerticalAlignment = Alignment.Bottom) {
                                if (series == null) {
                                    heading()
                                } else {
                                    PlayerText(
                                        listOfNotNull(series.takeUnless { row }, title.number, title.name)
                                            .joinToString(" · "),
                                        Modifier.padding(end = 12.dp),
                                        style = PlayerTheme.type.title,
                                        maxLines = 1,
                                    )
                                }
                                chapters.name(chapter)?.let {
                                    PlayerText(
                                        it,
                                        Modifier.padding(bottom = 2.dp),
                                        color = PlayerTheme.colors.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        val previewing = preview
                        Timeline(
                            shown = shown.toFloat() / duration,
                            playback = position.toFloat() / duration,
                            playing = playing,
                            marks = chapters.drop(1).map { it.startMs.toFloat() / duration },
                            onClick = {
                                val to = preview
                                if (to != null) {
                                    seek(to)
                                    preview = null
                                } else {
                                    toggle()
                                }
                            },
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .focusRequester(targets.getValue(Target.Timeline))
                                    .onFocusChanged {
                                        // Drop the preview on focus loss, not the initial unfocused callback.
                                        if (it.isFocused) {
                                            target = Target.Timeline
                                        } else if (timelineFocused) {
                                            preview = null
                                        }
                                        timelineFocused = it.isFocused
                                    }.onPreviewKeyEvent {
                                        val direction =
                                            when (it.key) {
                                                Key.DirectionLeft -> -1
                                                Key.DirectionRight -> 1
                                                else -> return@onPreviewKeyEvent false
                                            }
                                        if (it.type == KeyEventType.KeyDown) {
                                            val first = cues.skipMs(direction > 0)
                                            val step = direction * scrubStep(it.nativeKeyEvent.repeatCount, first)
                                            preview = ((preview ?: position) + step).coerceIn(0, end)
                                        }
                                        true
                                    },
                            onPick = pick@{ fraction, done ->
                                touched++
                                // Until the length is known, no place on the bar is a time.
                                if (title.durationMs <= 0) return@pick
                                val to = (fraction * title.durationMs).toLong()
                                if (done) {
                                    seek(to)
                                    preview = null
                                } else {
                                    preview = to
                                }
                            },
                            onCancelPick = { preview = null },
                            scrubKey = gestureKey,
                            preview =
                                previewing?.let { ms ->
                                    {
                                        ScrubPreview(
                                            ms,
                                            chapters.name(chapters.at(ms)),
                                            image = frame?.let { { it(ms) } },
                                        )
                                    }
                                },
                        )
                        Row(
                            Modifier.fillMaxWidth().padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PlayerText(time(shown), style = PlayerTheme.type.readout)
                            Box(
                                Modifier.weight(1f).padding(horizontal = 12.dp),
                                contentAlignment = Alignment.CenterEnd,
                            ) {
                                PlayerText(
                                    "Ends ${endsAt(((title.durationMs - shown) / rate).toLong())}",
                                    style = PlayerTheme.type.caption,
                                    color = PlayerTheme.colors.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                            PlayerText("${time(title.durationMs - shown + 999)} left", style = PlayerTheme.type.readout)
                        }
                        Spacer(Modifier.height(12.dp))
                        DockToolbar(
                            controls,
                            chapters,
                            chapter,
                            playing,
                            tracks,
                            targets,
                            { target = it },
                            show,
                            toggle,
                            showStats,
                            {
                                toggleStats()
                                show(Controls.Hidden)
                            },
                            {
                                seek(it)
                                // Keep the dock up while the viewer is still using it.
                                touched++
                            },
                            cues,
                            skipBy,
                            exit,
                        ) {
                            currentPosition
                        }
                    }
                    // Fade and slide only: the default expand would lay out the whole dock again every frame.
                    AnimatedVisibility(
                        browsing,
                        enter =
                            fadeIn(PlayerTheme.effects()) + slideInVertically(PlayerTheme.defaultSpatial()) { it / 4 },
                        exit = fadeOut(PlayerTheme.effects()),
                    ) {
                        // The chapter playing when the shelf opens, so position ticks don't recompose the cards.
                        val current = remember { chapters.at(position) }
                        Shelf(title, chapters, facts, queue, current, initialTab, chapterImage, still, pick, {
                            seek(it)
                            show(Controls.Hidden)
                        }) { dock(target) }
                    }
                }
                LaunchedEffect(controls) {
                    if (controls == Controls.Dock) {
                        val button = targets.getValue(restore)
                        if (restore == Target.Timeline) button.requestFocus() else button.requestAnnouncedFocus()
                    }
                }
            },
        )
        if (videoOnly) return@Box
        if (terminal) {
            if (conversionPending) Loading() else LaunchedEffect(focus) { focus.requestFocus() }
        } else if (controls == Controls.Hidden) {
            if (state == PlaybackState.Loading) Loading()
            // Takes focus back whenever no cue holds it.
            LaunchedEffect(shownCue == null) { if (shownCue == null) focus.requestFocus() }
        }
        if (reconnecting && state == PlaybackState.Loading) {
            PlayerText("Reconnecting…", Modifier.align(Alignment.Center).padding(top = 96.dp), color = Color.White)
        }
    }
}

private val Title.number get() =
    (kind as? TitleKind.Episode)?.let { kind ->
        listOfNotNull(kind.season?.let { "S$it" }, kind.episode?.let { "E$it" }).joinToString(" ").ifEmpty { null }
    }

private fun Title.about() = listOfNotNull(number, time(durationMs).takeIf { durationMs > 0 }).joinToString(" · ")

@Composable
private fun ShelfCard(
    name: String,
    caption: String,
    focus: FocusRequester?,
    open: () -> Unit,
    picture: @Composable () -> Unit,
) {
    Column(Modifier.width(224.dp)) {
        MediaCard(
            open,
            Modifier
                .then(focus?.let { Modifier.focusRequester(it) } ?: Modifier)
                .semantics {
                    contentDescription =
                        listOf(
                            name,
                            caption,
                        ).filter { it.isNotEmpty() }.joinToString()
                },
            aspectRatio = 16f / 9f,
        ) { picture() }
        PlayerText(
            name,
            Modifier.padding(top = 8.dp).clearAndSetSemantics {},
            style = PlayerTheme.type.label,
            maxLines = 1,
        )
        PlayerText(
            caption,
            Modifier.clearAndSetSemantics {},
            style = PlayerTheme.type.caption,
            color = PlayerTheme.colors.onSurfaceVariant,
        )
    }
}

/** Takes focus as it appears, so OK skips. */
@Composable
private fun SkipButton(
    marker: Marker,
    skip: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val label =
        when (marker) {
            is Marker.Intro -> "Skip intro"
            is Marker.Credits -> "Skip credits"
            is Marker.Commercial -> "Skip adverts"
            is Marker.Trailer -> "Skip trailer"
        }
    PlayerButton(
        ButtonAction(label, skip, PlayerIcons.SkipNext),
        Modifier.focusRequester(focus),
    )
    LaunchedEffect(Unit) { focus.requestAnnouncedFocus() }
}

private val SkipLength.backIcon get() =
    when (this) {
        SkipLength.Five -> PlayerIcons.Back5
        SkipLength.Ten -> PlayerIcons.Back10
        SkipLength.Thirty -> PlayerIcons.Back30
    }

private val SkipLength.forwardIcon get() =
    when (this) {
        SkipLength.Five -> PlayerIcons.Forward5
        SkipLength.Ten -> PlayerIcons.Forward10
        SkipLength.Thirty -> PlayerIcons.Forward30
    }

/** The frame is optional. Play now and Cancel must fit without scrolling sideways. */
@Composable
private fun UpNextCard(
    episode: Title,
    countdown: Countdown?,
    asking: Boolean,
    still: (@Composable (Artwork) -> Unit)?,
    play: () -> Unit,
    cancel: () -> Unit,
    skipCredits: (() -> Unit)?,
    onUp: () -> Unit,
    onDown: () -> Unit,
) {
    val title = listOfNotNull(episode.number, episode.name).joinToString(" · ")
    // Keep the live region stable while the visible clock and progress wave change every second.
    val announcement =
        remember(title, countdown?.total, asking) {
            val whenToPlay = countdown?.let { "Plays in ${it.remaining} seconds." } ?: "Play when ready."
            if (asking) "Still watching? Next: $title." else "Next episode: $title. $whenToPlay"
        }
    val density = LocalDensity.current
    val large = density.fontScale > 1.3f
    val actions =
        listOf(
            if (asking) {
                // At large text on a phone, the label needs the icon's room.
                ButtonAction("Keep watching", play, PlayerIcons.Play.takeUnless { large }, primary = true)
            } else {
                ButtonAction("Play now", play, PlayerIcons.Play, primary = true)
            },
            ButtonAction(if (asking) "Not now" else "Cancel", cancel),
        )
    val measurer = rememberTextMeasurer()
    val label = PlayerTheme.type.label
    val labels = remember(measurer, label) { actions.sumOf { measurer.measure(it.label, label).size.width } }
    // Two sets of button padding, the play icon and its spacing, and the connected gap.
    val rowWidth = 128.dp + with(density) { labels.toDp() }
    val focus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    val skipFocus = remember { FocusRequester() }
    val inline = skipCredits != null && !large
    Panel(
        Modifier.width(
            if (large) {
                520.dp
            } else if (inline) {
                610.dp
            } else if (asking) {
                530.dp
            } else {
                470.dp
            },
        ),
        over = PanelOver.Video,
        shape = PanelShape.Floating,
    ) {
        BoxWithConstraints(Modifier.panelScroll().padding(16.dp)) {
            val stacked = maxWidth < rowWidth
            // Room for all three side by side keeps the card one row shorter over the film.
            val together = inline && maxWidth >= rowWidth + 170.dp + 160.dp
            val frame = episode.still?.takeIf { !large && maxWidth >= rowWidth + 160.dp }
            val aboveSkip = if (stacked) cancelFocus else focus

            // Move only on key release, including when Skip credits returns to the row above it.
            fun target(button: FocusRequester) =
                Modifier
                    .focusRequester(button)
                    .focusProperties {
                        if (stacked && button == focus) right = cancelFocus
                        if (stacked && button == cancelFocus) left = focus
                    }.onPreviewKeyEvent { event ->
                        val up = event.key == Key.DirectionUp
                        if (!up && event.key != Key.DirectionDown) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyUp) {
                            if (up) {
                                when {
                                    button == skipFocus && !together -> aboveSkip.requestFocus()
                                    stacked && button == cancelFocus -> focus.requestFocus()
                                    else -> onUp()
                                }
                            } else {
                                when {
                                    stacked && button == focus -> cancelFocus.requestFocus()
                                    skipCredits != null && !together -> skipFocus.requestFocus()
                                    else -> onDown()
                                }
                            }
                        }
                        true
                    }

            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (frame != null && still != null) {
                    Box(Modifier.width(144.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp))) { still(frame) }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    PlayerText(
                        when {
                            asking -> "Still watching?"
                            countdown != null -> "Next episode in ${countdown.remaining} s"
                            else -> "Next episode"
                        },
                        Modifier.clearAndSetSemantics {},
                        style = PlayerTheme.type.readout,
                        color = PlayerTheme.colors.onSurfaceVariant,
                    )
                    PlayerText(
                        title,
                        Modifier.clearAndSetSemantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = announcement
                        },
                        style = PlayerTheme.type.title,
                        maxLines = if (stacked) 2 else 1,
                    )
                    if (countdown != null) {
                        MediaProgress(
                            countdown.remaining.toFloat() / countdown.total,
                            Modifier.padding(top = 4.dp).clearAndSetSemantics {},
                            active = true,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    if (stacked) {
                        PlayerButton(actions.first(), target(focus).fillMaxWidth())
                        PlayerButton(actions.last(), target(cancelFocus).fillMaxWidth())
                    } else {
                        val skip =
                            skipCredits?.takeIf { together }?.let {
                                ButtonAction(
                                    "Skip credits",
                                    it,
                                    PlayerIcons.SkipNext,
                                )
                            }
                        ButtonGroup(actions + listOfNotNull(skip)) {
                            target(listOf(focus, cancelFocus, skipFocus)[it])
                        }
                    }
                    if (skipCredits != null && !together) {
                        PlayerButton(
                            ButtonAction("Skip credits", skipCredits, PlayerIcons.SkipNext),
                            target(skipFocus).then(if (stacked) Modifier.fillMaxWidth() else Modifier),
                        )
                    }
                }
            }
            LaunchedEffect(stacked) { focus.requestAnnouncedFocus() }
        }
    }
}

private fun endsAt(remainingMs: Long): String =
    LocalTime
        .now()
        .plusSeconds(remainingMs.coerceAtLeast(0) / 1000)
        .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT))

/**
 * The dock's toolbar on its own, so it skips the work when only the position moves: it reads the
 * position through [position] when a button needs it, not while composing.
 */
@Composable
private fun DockToolbar(
    controls: Controls,
    chapters: List<Chapter>,
    chapter: Int,
    playing: Boolean,
    tracks: List<PlaybackTrack>,
    targets: Map<Target, FocusRequester>,
    onTarget: (Target) -> Unit,
    show: (Controls) -> Unit,
    toggle: () -> Unit,
    showStats: Boolean,
    toggleStats: () -> Unit,
    seek: (Long) -> Unit,
    cues: PlaybackCues,
    skip: (forward: Boolean) -> Unit,
    exit: () -> Unit,
    position: () -> Long,
) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        // Reserve the icon buttons first, including Close on TV, even for long track names.
        val trackSpace = maxWidth - (if (touch()) 464.dp else 412.dp) + if (chapters.isEmpty()) 104.dp else 0.dp
        // Five 48 dp buttons still fit a 320 dp phone when Play gives up its extra width.
        val playWidth = if (touch() && maxWidth < 288.dp) 48.dp else 64.dp
        val fontScale = LocalDensity.current.fontScale
        val languageWidth = 64.dp + 60.dp * fontScale
        val compact = trackSpace < maxOf(300.dp, languageWidth * 2)
        val audioWidth = (trackSpace - languageWidth).coerceIn(48.dp, 220.dp)
        val showFormat = audioWidth >= 220.dp * fontScale
        val mark = { to: Target ->
            Modifier.focusRequester(targets.getValue(to)).onFocusChanged {
                if (it.isFocused) onTarget(to)
            }
        }
        val keys =
            Modifier.onPreviewKeyEvent {
                if (it.key == Key.DirectionDown && controls == Controls.Dock) {
                    if (it.type == KeyEventType.KeyDown) show(Controls.Shelf)
                    true
                } else {
                    false
                }
            }
        val transport: @Composable () -> Unit = {
            if (chapters.isNotEmpty()) {
                ToolbarButton(PlayerIcons.SkipPrevious, null, {
                    val start = chapters.getOrNull(chapter)?.startMs ?: 0
                    seek(
                        if (position() - start > 3000 ||
                            chapter <= 0
                        ) {
                            start
                        } else {
                            chapters[chapter - 1].startMs
                        },
                    )
                })
            }
            if (touch()) ToolbarButton(cues.skipBack.backIcon, null, { skip(false) })
            PlayToggle(playing, toggle, mark(Target.Play).size(width = playWidth, height = 48.dp))
            if (touch()) ToolbarButton(cues.skipForward.forwardIcon, null, { skip(true) })
            if (chapters.isNotEmpty()) {
                ToolbarButton(PlayerIcons.SkipNext, null, {
                    chapters.getOrNull(chapter + 1)?.let { seek(it.startMs) }
                })
            }
        }
        val actions: @Composable () -> Unit = {
            val audio = tracks.firstOrNull { it.audio && it.selected }
            val subtitles = tracks.firstOrNull { !it.audio && it.selected }?.name() ?: "Off"
            val audioName = audio?.let { listOfNotNull(it.name(), it.format()).joinToString(" · ") }
            ToolbarButton(
                PlayerIcons.Audio,
                if (compact) null else audio?.audioLabel(showFormat) ?: "Audio",
                { show(Controls.Audio) },
                mark(Target.Audio).widthIn(max = audioWidth),
                contentDescription = "Audio, ${audioName ?: "No track selected"}",
            )
            ToolbarButton(
                PlayerIcons.Subtitles,
                if (compact) null else subtitles,
                { show(Controls.Subtitles) },
                mark(Target.Subtitles).widthIn(max = (trackSpace - audioWidth).coerceIn(48.dp, 200.dp)),
                contentDescription = "Subtitles, $subtitles",
            )
            ToolbarButton(PlayerIcons.Chapters, null, {
                show(if (controls == Controls.Shelf) Controls.Dock else Controls.Shelf)
            }, mark(Target.Chapters))
            ToolbarButton(
                PlayerIcons.Stats,
                null,
                toggleStats,
                mark(Target.Stats)
                    .background(
                        if (showStats) PlayerTheme.colors.primaryContainer else Color.Transparent,
                        RoundedCornerShape(50),
                    ).semantics {
                        stateDescription = if (showStats) "On" else "Off"
                    },
            )
            ToolbarButton(PlayerIcons.Settings, null, { show(Controls.Options) }, mark(Target.Options))
        }
        // Even without labels, Audio and Subtitles each need a 48 dp target.
        if (touch() && trackSpace < 96.dp) {
            Column(
                Modifier.panelScroll(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PlayerToolbar { transport() }
                PlayerToolbar(keys) { actions() }
            }
        } else {
            PlayerToolbar(keys) {
                transport()
                Spacer(Modifier.width(8.dp))
                actions()
                if (!touch()) ToolbarButton(PlayerIcons.ClosePlayer, null, exit)
            }
        }
    }
}

internal enum class PanelAction { Close, Done, BackToPlayback }

@Composable
internal fun PlayerPanel(
    title: String,
    close: () -> Unit,
    modifier: Modifier = Modifier,
    action: PanelAction = PanelAction.Close,
    content: @Composable () -> Unit,
) {
    val inspecting = LocalInspectionMode.current
    val entrance = remember { Animatable(if (inspecting) 0f else 1f) }
    val spring = PlayerTheme.defaultSpatial<Float>()
    LaunchedEffect(Unit) { entrance.animateTo(0f, spring) }
    Panel(
        // A pane title lets TalkBack say which window opened, such as Audio or Subtitles.
        modifier.semantics { paneTitle = title }.graphicsLayer {
            translationX =
                entrance.value * (size.width + 64.dp.toPx())
        },
        over = PanelOver.Video,
        shape = PanelShape.Floating,
    ) {
        Column(Modifier.padding(horizontal = 12.dp)) {
            val top = if (action == PanelAction.Close) 0.dp else 12.dp
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, top = top),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlayerText(title, Modifier.weight(1f), style = PlayerTheme.type.title)
                when (action) {
                    PanelAction.Done -> {
                        PlayerButton(ButtonAction("Done", close))
                    }

                    PanelAction.BackToPlayback -> {
                        ToolbarButton(
                            PlayerIcons.Back,
                            null,
                            close,
                            contentDescription = "Back to Playback",
                        )
                    }

                    PanelAction.Close -> {
                        ToolbarButton(
                            PlayerIcons.ClosePlayer,
                            null,
                            close,
                            contentDescription = "Close",
                        )
                    }
                }
            }
            Column(
                Modifier.panelScroll().padding(top = 4.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                content()
            }
        }
    }
}

@Composable
internal fun SeriesAudioPrompt(engine: OriginalPlayback) {
    val offer = engine.seriesAudioOffer ?: return
    PlayerDialog(onDismissRequest = { engine.answerSeriesAudio(false) }) {
        SeriesAudioQuestion(
            Locale.forLanguageTag(offer.code).displayLanguage,
            engine.seriesName,
            engine::answerSeriesAudio,
        )
    }
}

@Composable
private fun ScreenOffQuestion(answer: (Boolean) -> Unit) {
    DialogPanel("When the screen turns off, what should Shelfskip do?", Modifier.widthIn(max = 400.dp)) {
        Actions(
            listOf(
                ButtonAction("Pause video", { answer(false) }, primary = true),
                ButtonAction("Keep playing audio", { answer(true) }),
            ),
        )
    }
}

@Composable
private fun SeriesAudioQuestion(
    language: String,
    show: String?,
    answer: (Boolean) -> Unit,
) {
    val question = if (show == null) "Use $language for the whole series?" else "Use $language for all of $show?"
    DialogPanel(question, Modifier.widthIn(max = 400.dp)) {
        Actions(
            listOf(
                ButtonAction("Just this once", { answer(false) }, primary = true),
                ButtonAction("Whole series", { answer(true) }),
            ),
        )
    }
}

/** Which tracks a sheet lists: one kind from the dock's buttons, or both where only one button fits. */
internal enum class TrackKind { Audio, Subtitles, Both }

/** Tracks in a sheet from the right. It opens on the track in use, the audio one when it lists both. */
@Composable
internal fun TrackSheet(
    tracks: List<PlaybackTrack>,
    kind: TrackKind,
    select: (PlaybackTrack?) -> Unit,
    title: String =
        when (kind) {
            TrackKind.Audio -> "Audio"
            TrackKind.Subtitles -> "Subtitles"
            TrackKind.Both -> "Audio & subtitles"
        },
    lookup: (@Composable (() -> Unit) -> Unit)? = null,
    /** Starts on the search instead of the tracks. */
    searching: Boolean = false,
    mobile: Boolean = false,
    close: () -> Unit,
) {
    var searching by remember { mutableStateOf(searching) }
    if (searching && lookup != null) {
        lookup { searching = false }
        return
    }
    val start = remember { FocusRequester() }
    val audio = if (kind == TrackKind.Subtitles) emptyList() else tracks.filter { it.audio }
    val subtitles = if (kind == TrackKind.Audio) emptyList() else tracks.filter { !it.audio }
    val labels = (audio + subtitles).map { listOfNotNull(it.name(), it.format()).joinToString("  ") }
    // With no audio track to land on, focus goes to the panel's first button instead.
    val emptyAudio = kind == TrackKind.Audio && audio.isEmpty()
    PlayerPanel(
        title,
        close,
        Modifier
            .popoverListWidth(labels + title)
            .onPreviewKeyEvent {
                if (it.key != Key.DirectionLeft) return@onPreviewKeyEvent false
                if (it.type == KeyEventType.KeyDown) close()
                true
            }.then(if (emptyAudio) Modifier.focusRequester(start) else Modifier),
        action = if (mobile) PanelAction.Done else PanelAction.Close,
    ) {
        val caption = @Composable { text: String, semantics: Modifier ->
            PlayerText(
                text,
                semantics.padding(start = 16.dp, top = 8.dp, bottom = 4.dp),
                style = PlayerTheme.type.caption,
                color = PlayerTheme.colors.onSurfaceVariant,
            )
        }
        val heading = Modifier.semantics { heading() }
        val focusIf = { on: Boolean -> if (on) Modifier.focusRequester(start) else Modifier }
        if (kind != TrackKind.Subtitles) {
            if (kind == TrackKind.Both) caption("Audio", heading)
            if (audio.isEmpty()) caption("No audio tracks", Modifier)
            val playingAudio = audio.indexOfFirst { it.selected }.coerceAtLeast(0)
            audio.forEachIndexed { i, track ->
                ChoiceRow(
                    track.name(),
                    track.format(),
                    track.selected,
                    { select(track) },
                    focusIf(i == playingAudio),
                )
            }
        }
        if (kind != TrackKind.Audio) {
            if (kind == TrackKind.Both) caption("Subtitles", heading)
            if (lookup != null) ChoiceRow("Find subtitles", null, false, { searching = true })
            val shownSubtitles = subtitles.indexOfFirst { it.selected }
            val focusSubtitles = audio.isEmpty()
            ChoiceRow(
                "Off",
                null,
                shownSubtitles < 0,
                { select(null) },
                focusIf(focusSubtitles && shownSubtitles < 0),
            )
            subtitles.forEachIndexed { i, track ->
                ChoiceRow(
                    track.name(),
                    track.format(),
                    track.selected,
                    { select(track) },
                    focusIf(focusSubtitles && i == shownSubtitles),
                )
            }
        }
    }
    LaunchedEffect(Unit) { start.requestAnnouncedFocus() }
}

/** Chapters and info take the toolbar's place until the viewer goes back or picks a frame. */
@Composable
private fun Shelf(
    title: Title,
    chapters: List<Chapter>,
    facts: List<String>,
    queue: List<Title>,
    current: Int,
    initialTab: Int,
    chapterImage: @Composable (Int, Chapter) -> Unit,
    still: (@Composable (Artwork) -> Unit)?,
    pick: (Title) -> Unit,
    jump: (Long) -> Unit,
    close: () -> Unit,
) {
    val tabs =
        listOfNotNull("Chapters".takeIf { chapters.isNotEmpty() }, "Queue".takeIf { queue.isNotEmpty() }, "Info")
    var tab by remember { mutableIntStateOf(initialTab.coerceIn(0, tabs.lastIndex)) }
    val first = remember { FocusRequester() }
    Column(Modifier.padding(top = 16.dp)) {
        PlayerTabs(
            tabs,
            tab,
            { tab = it },
            Modifier.onPreviewKeyEvent {
                if (it.key != Key.DirectionUp) return@onPreviewKeyEvent false
                if (it.type == KeyEventType.KeyDown) close()
                true
            },
            selectedTabModifier = if (tabs[tab] == "Info") Modifier.focusRequester(first) else Modifier,
        )
        val large = LocalDensity.current.fontScale > 1.3f
        Box(Modifier.fillMaxWidth().height(if (large) 244.dp else 216.dp)) {
            if (tabs[tab] == "Chapters") {
                val list = rememberLazyListState(initialFirstVisibleItemIndex = (current - 1).coerceAtLeast(0))
                LazyRow(
                    modifier = Modifier.frostedEdges(list),
                    state = list,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    itemsIndexed(chapters) { i, chapter ->
                        val focus = first.takeIf { i == current.coerceAtLeast(0) }
                        ShelfCard(chapters.name(i).orEmpty(), time(chapter.startMs), focus, { jump(chapter.startMs) }) {
                            chapterImage(i, chapter)
                        }
                    }
                }
            } else if (tabs[tab] == "Queue") {
                val list = rememberLazyListState()
                LazyRow(
                    modifier = Modifier.frostedEdges(list),
                    state = list,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    val picture: @Composable (Title) -> Unit = {
                        (it.still ?: it.backdrop ?: it.poster)?.let { art -> still?.invoke(art) }
                    }
                    item { ShelfCard(title.name, "Playing now", first, close) { picture(title) } }
                    itemsIndexed(queue) { _, next ->
                        ShelfCard(next.name, next.about(), null, { pick(next) }) { picture(next) }
                    }
                }
            } else {
                Column(
                    Modifier.padding(start = 16.dp, top = 12.dp).widthIn(max = 640.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PlayerText(title.name, style = PlayerTheme.type.title, maxLines = 1)
                    if (facts.isNotEmpty()) {
                        PlayerText(facts.joinToString(" · "), color = PlayerTheme.colors.onSurfaceVariant, maxLines = 1)
                    }
                    title.summary?.let { PlayerText(it, maxLines = 4) }
                }
            }
        }
    }
    LaunchedEffect(Unit) { first.requestFocus() }
}

private fun exampleQualities(): List<StreamQuality> {
    val video = Track.Video(1, null, null, "h264", VideoFormat(1920, 1080, 8, DynamicRange.Sdr))
    val file = MediaPart("1", "", null, listOf(video), bitrateKbps = 12000)
    return listOf(StreamQuality(file), StreamQuality(file, StreamLimit.HD), StreamQuality(file, StreamLimit.SD))
}

@Preview(widthDp = 360, heightDp = 560)
@Composable
private fun QualityPicker() =
    DialogPreview(input = Input.Touch) {
        val choices = exampleQualities()
        PlayerPanel("Quality", {}, action = PanelAction.BackToPlayback) {
            StreamChoices(choices, choices[1], remember { FocusRequester() }, SLOW_EXAMPLE) {}
        }
    }

@Preview(widthDp = 360, heightDp = 480)
@Composable
private fun QualityFailure() =
    DialogPreview(input = Input.Touch) {
        val choices = exampleQualities()
        OptionsSheet(Options(), {}, true, {}, choices[1], choices, failure = "Plex couldn’t open Original (503).")
    }

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun ConversionPrompt(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = PlayerTheme(scene.profile, scene.layout) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Example(PlaybackState.Playing, Controls.Hidden, scene.profile, scene.layout)
        ConversionQuestion(ConversionRule.Compatibility, Incompatibility.Video.description, "Plex") {}
    }
}

private const val SLOW_EXAMPLE = "The stream delivered 5 Mbps. Original averages 12 Mbps."

@Preview(widthDp = 360, heightDp = 640)
@Preview(widthDp = 360, heightDp = 540, fontScale = 1.6f)
@Preview(widthDp = 915, heightDp = 412)
@Composable
private fun AutoQualityPrompt() =
    DialogPreview(input = Input.Touch) {
        ConversionQuestion(ConversionRule.AutoQuality, SLOW_EXAMPLE, "Jellyfin") {}
    }

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun ConversionNotice(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(
    PlaybackState.Playing,
    Controls.Hidden,
    scene.profile,
    scene.layout,
    qualityNotice = QualityNotice("Up to 720p · Stereo", SLOW_EXAMPLE),
)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun DirectStreamNotice(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(
    PlaybackState.Playing,
    Controls.Hidden,
    scene.profile,
    scene.layout,
    qualityNotice = QualityNotice("Original video and audio", Incompatibility.Container.description),
)

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun AudioConversionNotice() =
    Example(
        PlaybackState.Playing,
        Controls.Hidden,
        input = Input.Touch,
        qualityNotice = QualityNotice("Original video · Stereo", Incompatibility.Audio.description),
    )

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun OriginalNotice() =
    Example(
        PlaybackState.Playing,
        Controls.Hidden,
        input = Input.Touch,
        qualityNotice = QualityNotice("Back to Original", "The stream can keep up again."),
    )

@Composable
private fun Example(
    state: PlaybackState,
    controls: Controls = Controls.Dock,
    profile: DisplayProfile = DisplayProfile.Tv,
    layout: Layout = Layout.Backdrop,
    preview: Long? = null,
    tab: Int = 0,
    cue: Cue? = null,
    input: Input = Input.Remote,
    videoOnly: Boolean = false,
    options: Options = Options(),
    countdown: Countdown? = Countdown(7, 10),
    cues: PlaybackCues = PlaybackCues(),
    asking: Boolean = false,
    queue: List<Title> = emptyList(),
    touchLocked: Boolean = false,
    stats: PlaybackStats? = null,
    qualityNotice: QualityNotice? = null,
    conversionFailure: String? = null,
    subtitles: Boolean = true,
    chapters: Boolean = true,
    pip: Boolean = true,
    episode: Boolean = false,
    logo: String? = null,
    reconnecting: Boolean = false,
) = PreviewLogos(profile, input, layout) {
    val scene = @Composable { hue: Float ->
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to Color.hsv(hue, 0.55f, 0.75f),
                    0.62f to Color.hsv((hue + 20) % 360, 0.3f, 0.9f),
                    0.63f to Color.hsv((hue + 190) % 360, 0.45f, 0.35f),
                    1f to Color.hsv((hue + 200) % 360, 0.5f, 0.12f),
                ),
            ),
        )
    }
    PlayerScreen(
        state = state,
        reconnecting = reconnecting,
        controls = controls,
        qualityNotice = qualityNotice,
        conversionFailure = conversionFailure,
        showStats = stats != null,
        toggleStats = {},
        stats = { stats?.let { StatsPanel(it, false, 7_800_000_000L, 6240000) } },
        mobileBack = if (input == Input.Touch) remember { MobileBack() } else null,
        onCast = if (input == Input.Touch) ({}) else null,
        onSwipeDown = if (input == Input.Touch && pip) ({}) else null,
        onPictureInPicture = if (input == Input.Touch && pip) ({}) else null,
        options = { close ->
            val choices = exampleQualities()
            OptionsSheet(options, {}, input == Input.Touch, close, choices.first(), choices)
        },
        title =
            Title(
                "sample",
                if (episode) "The Ledger" else "Southern Passage",
                6240000,
                1927000,
                kind = if (episode) TitleKind.Episode("Harbour Lights", 2, 2) else TitleKind.Other,
                summary = "A ferry engineer takes the last night crossing south and finds the passage closed by fog.",
            ),
        position = 1927000,
        tracks =
            listOf(
                PlaybackTrack(0, 0, "audio/true-hd", "en", "Dolby Atmos", true, channels = 8),
                PlaybackTrack(0, 1, "audio/ac3", "en", null, false, channels = 6),
                PlaybackTrack(1, 0, "audio/ac3", "en", null, false, channels = 2, commentary = true),
                PlaybackTrack(2, 0, "application/x-subrip", "en", null, subtitles),
                PlaybackTrack(3, 0, "application/x-subrip", "en", "SDH", false, sdh = true),
                PlaybackTrack(4, 0, "application/pgs", "en", null, false, forced = true),
            ),
        chapters =
            listOf(0, 370, 872, 1385, 1900, 2412, 2935, 3450, 3962, 4518, 5080, 5710)
                .mapIndexed { i, s ->
                    Chapter(
                        s * 1000L,
                        listOf(
                            "Opening",
                            "The harbour",
                            "Night ferry",
                            "Customs",
                            "The lighthouse",
                            "Fog",
                            "Crossing",
                            "Engine trouble",
                            "The island",
                            "The storm",
                            "Landfall",
                            "End credits",
                        )[i],
                        Artwork("/$i"),
                    )
                }.takeIf { chapters }
                .orEmpty(),
        facts = listOf("2024", "M", "4K", "Dolby Vision Profile 8", "Dolby Atmos"),
        show = {},
        toggle = {},
        seek = {},
        select = {},
        lookup = {},
        exit = {},
        retry = {},
        otherVersion = {},
        frame = { scene(210f + it / 60000f) },
        chapterImage = { _, chapter -> scene(200f + chapter.startMs / 40000f) },
        initialPreview = preview,
        initialTab = tab,
        cue = cue,
        cues = cues,
        asking = asking,
        next =
            Title(
                "next",
                "The Breakwater",
                2580000,
                0,
                TitleKind.Episode("Southern Passage", 1, 9),
                still = Artwork("/next"),
            ),
        queue = queue,
        countdown = countdown,
        still = { scene(30f) },
        videoOnly = videoOnly,
        touchLocked = touchLocked,
        logo = logo,
        video = {
            scene(210f)
            if (stats != null) {
                Box(Modifier.fillMaxSize().padding(bottom = 36.dp), contentAlignment = Alignment.BottomCenter) {
                    PlayerText("There’s the last of the light.", style = PlayerTheme.type.title, color = Color.White)
                }
            }
        },
    )
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Dock(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(PlaybackState.Playing, profile = scene.profile, layout = scene.layout)

private val exampleStats =
    PlaybackStats(
        PlaybackStats.Source.Network,
        "Dolby Vision",
        3840,
        2160,
        DynamicRange.DolbyVision(8, DynamicRange.Hdr10),
        23.976f,
        18_600_000,
        24f,
        3,
        26_200,
        file = VideoFormat(3840, 2160, 10, DynamicRange.DolbyVision(8, DynamicRange.Hdr10)),
        inputTransfer = "PQ",
        decoder = VideoDecoder("c2.vendor.hevc.decoder", "video/hevc", "PQ"),
        screen = ScreenStats(1920, 1080, emptyList(), "System", null),
    )

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Stats(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(PlaybackState.Playing, Controls.Hidden, scene.profile, scene.layout, stats = exampleStats)

@Preview(device = "spec:width=915dp,height=412dp,orientation=landscape")
@Composable
private fun PhoneStats() =
    Example(
        PlaybackState.Playing,
        Controls.Hidden,
        input = Input.Touch,
        stats =
            exampleStats.copy(
                source = PlaybackStats.Source.Offline,
                averageVideoBitsPerSecond = null,
                decoder = VideoDecoder("c2.exynos.hevc.decoder", "video/hevc", "PQ"),
                screen = ScreenStats(2152, 2076, listOf("HDR10", "HDR10+", "HLG"), "System", 1.5f),
            ),
    )

@Preview(device = "spec:width=740dp,height=360dp,orientation=landscape")
@Composable
private fun UnknownStats() =
    Example(
        PlaybackState.Playing,
        Controls.Hidden,
        input = Input.Touch,
        stats =
            exampleStats.copy(
                file = null,
                range = null,
                videoCodec = "HEVC",
                inputTransfer = null,
                decoder = null,
                screen = null,
            ),
    )

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun LogoDock(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(PlaybackState.Playing, profile = scene.profile, layout = scene.layout, episode = true, logo = "tall")

@Preview(device = "id:tv_1080p")
@Composable
private fun LogoDockFilm() = Example(PlaybackState.Playing, logo = "wide")

@Preview(device = "id:tv_1080p")
@Preview(widthDp = 960, heightDp = 540, fontScale = 1.6f)
@Composable
private fun LogoDockMissing() = Example(PlaybackState.Playing, episode = true)

@Preview(device = "spec:width=915dp,height=412dp,orientation=landscape")
@Preview(widthDp = 640, heightDp = 320)
@Preview(widthDp = 640, heightDp = 360, fontScale = 1.6f)
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun LogoDockTouch() = Example(PlaybackState.Playing, input = Input.Touch, episode = true, logo = "tall")

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Paused() = Example(PlaybackState.Paused)

@Preview(device = "spec:width=915dp,height=412dp,orientation=landscape")
@Composable
private fun PhoneDock() = Example(PlaybackState.Playing, input = Input.Touch)

@Preview(widthDp = 320, heightDp = 400)
@Composable
private fun NarrowDock() = Example(PlaybackState.Playing, input = Input.Touch)

@Preview(widthDp = 320, heightDp = 568, fontScale = 2f)
@Preview(widthDp = 640, heightDp = 320)
@Composable
private fun DockWithoutChapters() = Example(PlaybackState.Paused, input = Input.Touch, chapters = false, pip = false)

@Preview(widthDp = 320, heightDp = 400)
@Preview(widthDp = 915, heightDp = 412)
@Composable
private fun DockSubtitlesOff() = Example(PlaybackState.Playing, input = Input.Touch, subtitles = false)

@Preview(device = "spec:width=915dp,height=412dp,orientation=landscape")
@Composable
private fun PhoneScrubbing() = Example(PlaybackState.Playing, input = Input.Touch, preview = 2_590_000)

@Preview(device = "spec:width=915dp,height=412dp,orientation=landscape")
@Composable
private fun PhoneShelf() = Example(PlaybackState.Playing, Controls.Shelf, input = Input.Touch)

@Preview(device = "spec:width=915dp,height=412dp,orientation=landscape")
@Composable
private fun PhoneLocked() = Example(PlaybackState.Playing, Controls.Hidden, input = Input.Touch, touchLocked = true)

@Preview(device = "spec:width=915dp,height=412dp,orientation=landscape")
@Composable
private fun PhoneTracks() = Example(PlaybackState.Playing, Controls.Audio, input = Input.Touch)

@Preview(widthDp = 960, heightDp = 540)
@Preview(widthDp = 1280, heightDp = 720, fontScale = 1.6f)
@Composable
private fun CommentaryTracks() =
    DialogPreview {
        val commentary = "Director’s commentary with the cinematographer and production designer"
        TrackSheet(
            listOf(
                PlaybackTrack(0, 0, "audio/ac3", "en", commentary, true, channels = 6),
                PlaybackTrack(1, 0, "application/x-subrip", "pt-BR", "Portuguese (Brazil) · SDH", false),
            ),
            TrackKind.Both,
            select = {},
            close = {},
        )
    }

@Preview(device = "spec:width=915dp,height=412dp,orientation=landscape")
@Composable
private fun PhoneOptions() = Example(PlaybackState.Playing, Controls.Options, input = Input.Touch)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun PassthroughOptions() =
    Example(
        PlaybackState.Playing,
        Controls.Options,
        options =
            Options(
                passthrough = true,
                fixedColours = "Set by ASS",
                sleep = SleepTimer.EndOfTitle,
                episode = true,
            ),
    )

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun PlaybackOptions(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(PlaybackState.Playing, Controls.Options, scene.profile, scene.layout)

@Preview(widthDp = 256, heightDp = 144)
@Composable
private fun PhonePictureInPicture() =
    Example(PlaybackState.Playing, Controls.Audio, input = Input.Touch, videoOnly = true)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Scrubbing(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(PlaybackState.Playing, profile = scene.profile, layout = scene.layout, preview = 2_590_000)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun SeriesPromptPreview(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = PlayerTheme(scene.profile, scene.layout) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Example(PlaybackState.Playing, Controls.Audio, scene.profile, scene.layout)
        SeriesAudioQuestion("English", "Harbour Lights") {}
    }
}

@Preview(widthDp = 360, heightDp = 480, fontScale = 1.6f)
@Composable
private fun SeriesPromptPhone() =
    DialogPreview(input = Input.Touch) {
        SeriesAudioQuestion("Japanese", "Harbour Lights") {}
    }

@Preview(widthDp = 360, heightDp = 480, fontScale = 1.6f)
@Preview(widthDp = 915, heightDp = 412)
@Composable
private fun ScreenOffPrompt() = DialogPreview(input = Input.Touch) { ScreenOffQuestion {} }

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Tracks(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(PlaybackState.Playing, Controls.Subtitles, scene.profile, scene.layout)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun AudioTracks(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(PlaybackState.Playing, Controls.Audio, scene.profile, scene.layout)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Chapters(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(PlaybackState.Playing, Controls.Shelf, scene.profile, scene.layout)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun SkipIntro(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(
    PlaybackState.Playing,
    Controls.Hidden,
    scene.profile,
    scene.layout,
    cue = Cue.Skip(Marker.Intro(0, 90_000)),
)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun SkipAdverts(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(
    PlaybackState.Playing,
    Controls.Hidden,
    scene.profile,
    scene.layout,
    cue = Cue.Skip(Marker.Commercial(570_000, 660_000)),
)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun UpNext(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(
    PlaybackState.Playing,
    Controls.Hidden,
    scene.profile,
    scene.layout,
    cue = Cue.UpNext(Marker.Credits(6_000_000, 6_240_000, true)),
)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun ManualNext(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(PlaybackState.Ended, Controls.Hidden, scene.profile, scene.layout, cue = Cue.UpNext(), countdown = null)

@Preview(device = "spec:width=915dp,height=412dp,orientation=landscape")
@Preview(widthDp = 320, heightDp = 568)
@Preview(widthDp = 320, heightDp = 568, fontScale = 2f)
@Preview(widthDp = 412, heightDp = 915)
@Preview(widthDp = 640, heightDp = 320, fontScale = 2f)
@Composable
private fun TouchNext() =
    Example(
        PlaybackState.Playing,
        Controls.Hidden,
        cue = Cue.UpNext(Marker.Credits(6_000_000, 6_240_000, true)),
        input = Input.Touch,
    )

@Preview(widthDp = 320, heightDp = 568, fontScale = 2f)
@Composable
private fun TouchManualNext() =
    Example(PlaybackState.Ended, Controls.Hidden, cue = Cue.UpNext(), input = Input.Touch, countdown = null)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun StillWatchingCard() =
    Example(PlaybackState.Ended, Controls.Hidden, cue = Cue.UpNext(), countdown = null, asking = true)

@Preview(widthDp = 960, heightDp = 540)
@Preview(widthDp = 960, heightDp = 540, fontScale = 1.6f)
@Composable
private fun QueueShelf(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(PlaybackState.Playing, Controls.Shelf, scene.profile, scene.layout, tab = 1, queue = exampleQueue)

private val exampleQueue =
    listOf("The Breakwater", "Slack Water", "A Light at Cape Farewell").mapIndexed { index, name ->
        val kind = TitleKind.Episode("Southern Passage", 1, 9 + index)
        Title("$index", name, 2_580_000, 0, kind, still = Artwork("/$index"))
    }

@Preview(widthDp = 412, heightDp = 915)
@Preview(widthDp = 320, heightDp = 568, fontScale = 2f)
@Composable
private fun TouchStillWatching() =
    Example(
        PlaybackState.Ended,
        Controls.Hidden,
        cue = Cue.UpNext(),
        input = Input.Touch,
        countdown = null,
        asking = true,
    )

@Preview(device = "spec:width=915dp,height=412dp,orientation=landscape")
@Composable
private fun PhoneSkipLengths() =
    Example(
        PlaybackState.Playing,
        input = Input.Touch,
        cues = PlaybackCues(skipBack = SkipLength.Five, skipForward = SkipLength.Thirty),
    )

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Info() = Example(PlaybackState.Playing, Controls.Shelf, tab = 1)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Starting() = Example(PlaybackState.Loading, Controls.Hidden)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Reconnecting() = Example(PlaybackState.Loading, Controls.Hidden, reconnecting = true)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun MissingOriginal(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(
    PlaybackState.Failed("Original unavailable", Recovery.MissingOriginal),
    profile = scene.profile,
    layout = scene.layout,
)

@Preview(device = "spec:width=915dp,height=412dp,orientation=landscape")
@Composable
private fun PhoneMissingOriginal() =
    Example(PlaybackState.Failed("Original unavailable", Recovery.MissingOriginal), input = Input.Touch)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Failed(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(
    PlaybackState.Failed("Decoder unavailable", Recovery.ChooseVersion, Incompatibility.Video),
    conversionFailure = "Converting would remove your selected subtitles.",
    profile = scene.profile,
    layout = scene.layout,
)

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun UnsupportedContainer() =
    Example(
        PlaybackState.Failed("Unsupported container", Recovery.None, Incompatibility.Container),
        input = Input.Touch,
    )

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Interrupted(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = Example(
    PlaybackState.Failed("Connection lost", Recovery.RetryOriginal),
    profile = scene.profile,
    layout = scene.layout,
)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Unsupported() = Example(PlaybackState.CannotShowHdrCorrectly)

private val formatNames =
    mapOf(
        "ac3" to "Dolby Digital",
        "eac3" to "Dolby Digital+",
        "eac3-joc" to "Dolby Atmos",
        "true-hd" to "TrueHD",
        "vnd.dts" to "DTS",
        "vnd.dts.hd" to "DTS-HD",
        "mp4a-latm" to "AAC",
        "aac" to "AAC",
        "flac" to "FLAC",
        "opus" to "Opus",
        "mpeg" to "MP3",
        "raw" to "PCM",
        "subrip" to "SRT",
        "ssa" to "SSA",
        "pgs" to "PGS",
        "vobsub" to "VobSub",
        "dvbsubs" to "DVB",
        "ttml+xml" to "TTML",
        "vtt" to "WebVTT",
    )

private val PlaybackTrack.languageName
    get() = language?.let { Locale.forLanguageTag(it).displayLanguage }?.takeIf(String::isNotBlank)

/** The language, and the file's own name for the track when it adds something, such as "English · SDH". */
private fun PlaybackTrack.name(): String {
    val named = label?.takeIf(String::isNotBlank)
    val language = languageName?.takeUnless { named?.contains(it, ignoreCase = true) == true }
    return buildList {
        language?.let(::add)
        if (commentary && named?.contains("commentary", true) != true) add("Commentary")
        if (forced && named?.contains("forced", true) != true) add("Forced")
        if (sdh && named?.contains("SDH", true) != true) add("SDH")
        named?.let(::add)
    }.joinToString(" · ").ifEmpty { "Unknown language" }
}

/** A channel count alone doesn't distinguish 5.1 from 6.0. */
private fun PlaybackTrack.format(): String? {
    val codec = mime?.substringAfter('/')?.removePrefix("x-")?.let { formatNames[it] ?: it }
    return listOfNotNull(if (onlineId != null) "Online" else null, codec, channels?.let { "$it ch" })
        .joinToString(" · ")
        .ifEmpty { null }
}

/** Keep the language readable when the toolbar has no room for the full audio format. */
private fun PlaybackTrack.audioLabel(includeFormat: Boolean): String {
    if (!includeFormat) return languageName ?: name()
    return listOfNotNull(languageName ?: label, format()).joinToString(" · ").ifEmpty { "Audio" }
}

@Preview(device = "spec:width=915dp,height=412dp,orientation=landscape")
@Composable
private fun PhoneFailed() =
    Example(PlaybackState.Failed("Connection lost", Recovery.RetryOriginal), input = Input.Touch, touchLocked = true)
