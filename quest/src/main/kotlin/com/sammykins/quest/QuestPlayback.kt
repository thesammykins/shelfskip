package com.sammykins.quest

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.feature.player.OpenDownload
import com.sammykins.player.feature.player.OpenExtra
import com.sammykins.player.feature.player.OpenPlayer
import com.sammykins.player.feature.player.PlayerQueue
import com.sammykins.player.feature.player.PlayerStart
import com.sammykins.player.feature.settings.Settings
import com.sammykins.player.model.StillWatching
import com.sammykins.player.shared.PlaybackSystemBars

class CinemaPlayback : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as QuestApplication
        if (app.cinema == null) return finish()
        window.setFormat(android.graphics.PixelFormat.TRANSLUCENT)
        window.setBackgroundDrawableResource(android.R.color.transparent)
        setContent {
            PlaybackSystemBars(window, immersive = true)
            val settings by app.settings.values.collectAsState(null)
            val video = app.video ?: return@setContent
            app.QuestPlayback(video, settings ?: return@setContent)
        }
    }
}

@Composable
internal fun QuestApplication.QuestPlayback(
    video: Video,
    current: Settings,
) {
    val close = {
        if (this.video === video) {
            this.video = null
        }
    }
    BackHandler {
        val session = cinema
        if (session != null && session.browsing) session.browsing = false else close()
    }
    // Both surfaces attach to the same request, decoder and progress writer.
    key(video) {
        CompositionLocalProvider(
            LocalViewModelStoreOwner provides video,
        ) {
            PlayerTheme(input = Input.Touch, panelTheme = current.theme, playbackActive = true) {
                Playback(this@QuestPlayback, video, current, close)
                val control = video.remote.current
                LaunchedEffect(control) {
                    if (control != null && video.resumeOnAttach) {
                        video.resumeOnAttach = false
                        if (!control.playing) control.toggle()
                    }
                }
            }
        }
    }
}

@Composable
private fun Playback(
    app: QuestApplication,
    video: Video,
    settings: Settings,
    close: () -> Unit,
) {
    // Nothing here notes controller or hand input, so an idle check would interrupt someone watching.
    val cues = settings.cues.copy(stillWatching = StillWatching.Never)
    when (video) {
        is Video.Stream -> {
            val storageId = video.server?.storageId ?: requireNotNull(video.home).storageId
            OpenPlayer(
                video.server,
                video.id,
                video.start,
                app.downloads(storageId),
                close,
                quality = settings.quality,
                output = settings.playback,
                cues = cues,
                remote = video.remote,
                resolved = video.details,
                home = video.home,
                onNextDownload = { id -> app.video = Video.Download(storageId, id, null) },
                onOtherVersion = {
                    app.chooseVersion = video.id
                    close()
                },
                onNext =
                    if (video.group != null) {
                        null
                    } else {
                        { id, part, ms, details ->
                            app.video = Video.Stream(video.server, id, PlayerStart(part, ms), details)
                        }
                    },
                queue =
                    video.group?.let { group ->
                        PlayerQueue(emptyList()) {
                            app.advance = group
                            close()
                        }
                    },
            )
        }

        is Video.Download -> {
            OpenDownload(
                app.downloads(video.storageId),
                video.id,
                video.server,
                close,
                output = settings.playback,
                cues = cues,
                remote = video.remote,
                onNext = { id ->
                    app.video = Video.Download(video.storageId, id, video.server)
                },
            )
        }

        is Video.Extra -> {
            OpenExtra(video.server, video.id, close, output = settings.playback, remote = video.remote, cues = cues)
        }
    }
}
