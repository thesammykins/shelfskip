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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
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
import com.sammykins.player.feature.player.HomeResume
import com.sammykins.player.feature.player.JellyfinPlayer
import com.sammykins.player.feature.player.OpenDownload
import com.sammykins.player.feature.player.OpenExtra
import com.sammykins.player.feature.player.OpenPlayer
import com.sammykins.player.feature.player.PlayerPictureInPicture
import com.sammykins.player.feature.player.PlayerStart
import com.sammykins.player.feature.settings.Settings
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.shared.PlaybackSystemBars

internal sealed interface Video

internal class JellyfinVideo(
    val id: String,
    val part: String?,
    val offset: Long,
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
    val queued: Boolean = false,
    val home: HomeResume? = null,
) : Video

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
            cues = settings.cues,
            onNext = nextDownload,
        )
    }
}

internal fun EntryProviderScope<Any>.jellyfinPlayers(
    server: Jellyfin,
    downloads: Downloads,
    settings: Settings,
    quality: PlaybackQuality,
    replace: (Video) -> Unit,
    exit: (Video) -> Unit,
    otherVersion: (JellyfinVideo) -> Unit,
    pip: PlayerPictureInPicture? = null,
    cast: ((CastMedia) -> CastPlayback?)? = null,
) {
    downloadPlayer(Provider.Jellyfin, null, downloads, settings, pip, { replace(LocalPlayer(it)) }, exit)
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
            onNext = { replace(JellyfinVideo(it.titleId, it.partId, it.startMs)) },
            pip = pip,
            cast = cast,
            onOtherVersion = { otherVersion(route) },
        ) { exit(route) }
    }
}

internal fun EntryProviderScope<Any>.players(
    server: PlexServer?,
    downloads: Downloads,
    settings: Settings,
    quality: PlaybackQuality,
    handoff: PlayerHandoff,
    replace: (Video) -> Unit,
    exit: () -> Unit,
    otherVersion: (Player) -> Unit,
    advance: () -> Unit,
    pip: PlayerPictureInPicture? = null,
    cast: ((CastMedia) -> CastPlayback?)? = null,
) {
    val nextDownload = { id: Int -> replace(LocalPlayer(id)) }
    downloadPlayer(Provider.Plex, server, downloads, settings, pip, nextDownload) { exit() }
    entry<ExtraPlayer> {
        NotePlayerOpened(it, Provider.Plex)
        OpenExtra(checkNotNull(server), it.extraId, exit, output = settings.playback, pip = pip)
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
            onOtherVersion = { otherVersion(route) },
            quality = quality,
            cues = settings.cues,
            resolved = resolved,
            onNext =
                if (route.queued) {
                    null
                } else {
                    { id, part, ms, details ->
                        replace(handoff.prepare(checkNotNull(server), Player(id, PlayerStart(part, ms)), details))
                    }
                },
            onEnd = if (route.queued) advance else exit,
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
        val settings = request.settings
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
                                if (settings.airPlay) airPlay(context, media) else null,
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
            val back = remember { mutableStateListOf<Any>(request.initial) }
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
                                    settings,
                                    request.quality,
                                    replace = { back[0] = it },
                                    exit = { finish() },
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
                                settings,
                                request.quality,
                                request.handoff,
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
                                advance = {
                                    setResult(RESULT_OK, Intent().putExtra("playback", request.id))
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
