package com.sammykins.quest

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.feature.player.OpenDownload
import com.sammykins.player.feature.player.OpenExtra
import com.sammykins.player.feature.player.OpenPlayer
import com.sammykins.player.feature.player.PlayerStart
import com.sammykins.player.feature.settings.Settings
import com.sammykins.player.shared.PlaybackSystemBars

class VideoActivity : ComponentActivity() {
    private val app get() = application as QuestApplication
    private var showing: Video? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val video = app.video
            SideEffect { showing = video }
            if (video == null) {
                LaunchedEffect(Unit) { finishAndRemoveTask() }
                return@setContent
            }
            val close = {
                if (app.video === video) {
                    app.video = null
                    finishAndRemoveTask()
                }
            }
            BackHandler(onBack = close)
            val settings by app.settings.values.collectAsState(null)
            val current = settings ?: return@setContent
            PlaybackSystemBars(window, immersive = false)
            // Reusing the task keeps its position. Replacing its request must still clear the old
            // PlayerModel (including its decoder and final bookmark), even for the same title.
            key(video) {
                CompositionLocalProvider(
                    LocalViewModelStoreOwner provides rememberViewModelStoreOwner(),
                ) {
                    PlayerTheme(input = Input.Touch, panelTheme = current.theme, playbackActive = true) {
                        Playback(video, current, close)
                    }
                }
            }
        }
    }

    @Composable
    private fun Playback(
        video: Video,
        settings: Settings,
        close: () -> Unit,
    ) {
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
                    cues = settings.cues,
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
                    onEnd = {
                        app.advance = video.group
                        close()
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
                    cues = settings.cues,
                    remote = video.remote,
                    onNext = { id ->
                        app.video = Video.Download(video.storageId, id, video.server)
                    },
                )
            }

            is Video.Extra -> {
                OpenExtra(video.server, video.id, close, output = settings.playback, remote = video.remote)
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing && app.video === showing) app.video = null
        super.onDestroy()
    }
}
