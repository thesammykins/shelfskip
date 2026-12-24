package com.sammykins.player

import android.app.PictureInPictureUiState
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.rememberAttachedDisplay
import com.sammykins.player.core.downloads.Downloads
import com.sammykins.player.diagnostics.Area
import com.sammykins.player.diagnostics.Diagnostics
import com.sammykins.player.diagnostics.Field
import com.sammykins.player.diagnostics.Provider
import com.sammykins.player.feature.player.CastMedia
import com.sammykins.player.feature.player.CastPlayback
import com.sammykins.player.feature.player.ConversionControls
import com.sammykins.player.feature.player.HomeResume
import com.sammykins.player.feature.player.JellyfinPlayer
import com.sammykins.player.feature.player.LastInput
import com.sammykins.player.feature.player.OpenDownload
import com.sammykins.player.feature.player.OpenExtra
import com.sammykins.player.feature.player.OpenPlayer
import com.sammykins.player.feature.player.PlayerPictureInPicture
import com.sammykins.player.feature.player.PlayerQueue
import com.sammykins.player.feature.player.PlayerStart
import com.sammykins.player.feature.player.ScreenOffPlayback
import com.sammykins.player.feature.settings.PlayerSettings
import com.sammykins.player.feature.settings.Settings
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.shared.PlaybackSystemBars

internal sealed interface Video

internal class JellyfinVideo(
    val id: String,
    val part: String?,
    val offset: Long,
    /** What follows in a collection or playlist, or null when the viewer opened this title alone. */
    val queue: List<Title>? = null,
    /** What is left of a split film once an earlier part has played. */
    val laterParts: List<Title>? = null,
) : Video

internal data class LocalPlayer(
    val downloadId: Int,
) : Video

internal class ExtraPlayer(
    val extraId: String,
) : Video

internal data class Player(
    val titleId: String,
    val start: PlayerStart? = null,
    val launcherVisit: Long? = null,
    val queue: List<Title>? = null,
    val home: HomeResume? = null,
    /** False once the trailers before this film have played. */
    val trailers: Boolean = true,
) : Video

/** The trailers still to play, ending with the film's own title, and the [film] to open after them. */
internal data class TrailersFirst(
    val next: List<Title>,
    val film: Player,
) : Video {
    /** What to play after this trailer: [title], or the one after it for null. */
    fun after(title: Title?): Video {
        val rest = if (title == null) next.drop(1) else next.dropWhile { it.id != title.id }
        return if (rest.size > 1) copy(next = rest) else film
    }
}

/** Keep resolved Plex data out of navigation keys and Android intents. */
internal class PlayerHandoff {
    private var pending: Triple<PlexServer, Player, TitleDetails>? = null

    fun prepare(
        server: PlexServer,
        player: Player,
        resolved: TitleDetails?,
    ): Player {
        val start = player.start
        val part =
            resolved?.versions?.firstNotNullOfOrNull { version ->
                version.parts.singleOrNull()?.takeIf { it.id == start?.partId }
            }
        val route =
            if (start != null && part != null) {
                player.copy(start = start.copy(rendition = part.rendition, guid = resolved.owner(part).guid))
            } else {
                player
            }
        pending = resolved?.let { Triple(server, route, it) }
        return route
    }

    fun take(
        server: PlexServer?,
        player: Player,
    ): TitleDetails? = pending?.takeIf { it.first === server && it.second == player }?.third.also { pending = null }
}

/** Notes which service a player opened for, once per route rather than per recomposition. */
@Composable
internal fun NotePlayerOpened(
    route: Any,
    provider: Provider,
) {
    LaunchedEffect(route) { Diagnostics.record(Area.Playback, "opened") { name(Field.Provider, provider) } }
}

private fun EntryProviderScope<Any>.downloadPlayer(
    provider: Provider,
    server: PlexServer?,
    downloads: Downloads,
    settings: Settings,
    screenOff: ScreenOffPlayback,
    pip: PlayerPictureInPicture?,
    nextDownload: (Int) -> Unit,
    exit: (LocalPlayer) -> Unit,
) {
    entry<LocalPlayer> { route ->
        NotePlayerOpened(route, provider)
        OpenDownload(
            downloads,
            route.downloadId,
            server,
            { exit(route) },
            output = settings.playback,
            pip = pip,
            screenOff = screenOff,
            cues = settings.cues,
            onNext = nextDownload,
        )
    }
}

internal fun EntryProviderScope<Any>.jellyfinPlayers(
    server: Jellyfin,
    downloads: Downloads,
    currentSettings: State<Settings>,
    quality: PlaybackQuality,
    store: PlayerSettings,
    replace: (Video) -> Unit,
    exit: (Video) -> Unit,
    advance: (JellyfinVideo, titleId: String?) -> Unit,
    otherVersion: (JellyfinVideo) -> Unit,
    pip: PlayerPictureInPicture? = null,
    cast: ((CastMedia) -> CastPlayback?)? = null,
) {
    val settings = currentSettings.value
    val screenOff = ScreenOffPlayback({ currentSettings.value.playWithScreenOff }, store::setPlayWithScreenOff)
    downloadPlayer(Provider.Jellyfin, null, downloads, settings, screenOff, pip, { replace(LocalPlayer(it)) }, exit)
    entry<JellyfinVideo> { route ->
        NotePlayerOpened(route, Provider.Jellyfin)
        JellyfinPlayer(
            server,
            route.id,
            route.part,
            route.offset,
            quality,
            settings.playback,
            settings.cues,
            downloads,
            conversion = ConversionControls(settings.conversion, store::setConversion),
            onNext = { replace(JellyfinVideo(it.titleId, it.partId, it.startMs)) },
            pip = pip,
            screenOff = screenOff,
            cast = cast,
            onOtherVersion = { otherVersion(route) },
            queue = route.queue?.let { rest -> PlayerQueue(rest) { advance(route, it?.cardId) } },
            laterParts = route.laterParts,
            onPart = { part, start, rest ->
                replace(JellyfinVideo(part.id, part.id, start, route.queue, laterParts = rest))
            },
        ) { exit(route) }
    }
}

internal fun EntryProviderScope<Any>.players(
    server: PlexServer?,
    downloads: Downloads,
    currentSettings: State<Settings>,
    quality: PlaybackQuality,
    handoff: PlayerHandoff,
    store: PlayerSettings,
    replace: (Video) -> Unit,
    exit: () -> Unit,
    otherVersion: (Player) -> Unit,
    advance: (titleId: String?) -> Unit,
    pip: PlayerPictureInPicture? = null,
    cast: ((CastMedia) -> CastPlayback?)? = null,
) {
    val nextDownload = { id: Int -> replace(LocalPlayer(id)) }
    val settings = currentSettings.value
    val screenOff = ScreenOffPlayback({ currentSettings.value.playWithScreenOff }, store::setPlayWithScreenOff)
    downloadPlayer(Provider.Plex, server, downloads, settings, screenOff, pip, nextDownload) { exit() }
    entry<ExtraPlayer> {
        NotePlayerOpened(it, Provider.Plex)
        OpenExtra(
            checkNotNull(server),
            it.extraId,
            exit,
            output = settings.playback,
            pip = pip,
            screenOff = screenOff,
            cues = settings.cues,
        )
    }
    entry<Player> { route ->
        NotePlayerOpened(route, Provider.Plex)
        val resolved = remember(route) { handoff.take(server, route) }
        OpenPlayer(
            server,
            route.titleId,
            route.start,
            downloads,
            exit,
            home = route.home,
            cast = cast,
            onNextDownload = nextDownload,
            output = settings.playback,
            pip = pip,
            screenOff = screenOff,
            onOtherVersion = { otherVersion(route) },
            conversion = ConversionControls(settings.conversion, store::setConversion),
            quality = quality,
            cues = settings.cues,
            resolved = resolved,
            onNext =
                if (route.queue != null) {
                    null
                } else {
                    { id, part, ms, details ->
                        replace(handoff.prepare(checkNotNull(server), Player(id, PlayerStart(part, ms)), details))
                    }
                },
            queue = route.queue?.let { rest -> PlayerQueue(rest) { advance(it?.cardId) } },
            // Only before a film picked on its own, not between the films of a playlist.
            onTrailers =
                if (route.trailers && route.queue == null) {
                    { replace(TrailersFirst(it, route.copy(trailers = false))) }
                } else {
                    null
                },
        )
    }
    entry<TrailersFirst> { route ->
        NotePlayerOpened(route, Provider.Plex)
        OpenExtra(
            checkNotNull(server),
            route.next.first().id,
            exit,
            output = settings.playback,
            pip = pip,
            screenOff = screenOff,
            cues = settings.cues,
            trailers = PlayerQueue(route.next.drop(1)) { replace(route.after(it)) },
        )
    }
}

/** The same process owns both windows. A replacement or a viewer change invalidates the old window. */
internal class TouchPlayback(
    val initial: Video,
    val server: PlexServer?,
    val jellyfin: Jellyfin?,
    val downloads: Downloads,
    val settings: Settings,
    val quality: PlaybackQuality,
    val headset: Boolean,
    val handoff: PlayerHandoff,
) {
    val id = SystemClock.elapsedRealtimeNanos()
}

/** Android pins an entire activity. Keep the catalogue in MainActivity underneath this one. */
class PlaybackActivity : ComponentActivity() {
    private val pip = PlayerPictureInPicture(this)
    private val app get() = application as PlayerApplication
    private val requestId get() = intent.getLongExtra("playback", -1)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val request = app.playback?.takeIf { it.id == requestId } ?: return finish()
        val cast =
            if (request.headset) {
                null
            } else {
                applicationContext.let { context ->
                    { media: CastMedia ->
                        // With AirPlay off, nothing of it is built and nothing looks for its receivers.
                        senders(
                            listOfNotNull(
                                googleCast(context, media),
                                if (request.settings.airPlay) airPlay(context, media) else null,
                            ),
                        )
                    }
                }
            }
        setContent {
            if (app.playback !== request) {
                LaunchedEffect(Unit) { finish() }
                return@setContent
            }
            // Up Next replaces the first episode. Retain it when Android rebuilds this window.
            val back = retain(request) { mutableStateListOf<Any>(request.initial) }
            val currentSettings = app.settings.values.collectAsState(request.settings)
            val settings by currentSettings
            val profile = settings.profile.resolve(rememberAttachedDisplay())
            PlaybackSystemBars(window, immersive = !request.headset)
            PlayerTheme(
                profile = profile,
                layout = settings.layout.resolve(profile),
                panelTheme = settings.theme,
                background = settings.background.takeUnless { request.headset },
                input = Input.Touch,
                playbackActive = true,
            ) {
                NavDisplay(
                    backStack = back,
                    onBack = { finish() },
                    entryDecorators =
                        listOf(
                            rememberSaveableStateHolderNavEntryDecorator(),
                            rememberViewModelStoreNavEntryDecorator(),
                        ),
                    entryProvider =
                        entryProvider {
                            if (request.jellyfin != null) {
                                jellyfinPlayers(
                                    request.jellyfin,
                                    request.downloads,
                                    currentSettings,
                                    request.quality,
                                    app.settings,
                                    replace = { back[0] = it },
                                    exit = { finish() },
                                    advance = { _, next ->
                                        setResult(
                                            RESULT_OK,
                                            Intent().putExtra("playback", request.id).putExtra("next", next),
                                        )
                                        finish()
                                    },
                                    otherVersion = {
                                        setResult(
                                            RESULT_OK,
                                            Intent().putExtra("title", it.id).putExtra("playback", request.id),
                                        )
                                        finish()
                                    },
                                    pip = pip,
                                    cast = cast,
                                )
                                return@entryProvider
                            }
                            players(
                                request.server,
                                request.downloads,
                                currentSettings,
                                request.quality,
                                request.handoff,
                                app.settings,
                                replace = { back[0] = it },
                                exit = ::finish,
                                otherVersion = {
                                    setResult(
                                        RESULT_OK,
                                        Intent()
                                            .putExtra("title", it.titleId)
                                            .putExtra("resume", it.start == null)
                                            .putExtra("playback", request.id),
                                    )
                                    finish()
                                },
                                advance = { next ->
                                    setResult(
                                        RESULT_OK,
                                        Intent().putExtra("playback", request.id).putExtra("next", next),
                                    )
                                    finish()
                                },
                                pip = pip,
                                cast = cast,
                            )
                        },
                )
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing && app.playback?.id == requestId) app.playback = null
        super.onDestroy()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        LastInput.note()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        pip.onUserLeaveHint()
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pip.onModeChanged(isInPictureInPictureMode)
    }

    override fun onPictureInPictureUiStateChanged(pipState: PictureInPictureUiState) {
        super.onPictureInPictureUiStateChanged(pipState)
        if (Build.VERSION.SDK_INT >= 35 && pipState.isTransitioningToPip) pip.onEntering()
    }
}
