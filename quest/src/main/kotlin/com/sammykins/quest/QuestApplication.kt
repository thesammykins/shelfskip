package com.sammykins.quest

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.sammykins.player.feature.player.HomeResume
import com.sammykins.player.feature.player.PlaybackRemote
import com.sammykins.player.feature.player.PlayerStart
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.shared.MediaApplication
import okhttp3.Call
import java.io.IOException

/** Requests stay in this process. A restored task after process death must go through sign-in again. */
internal sealed class Video {
    val remote = PlaybackRemote()

    class Stream(
        val server: PlexServer?,
        val id: String,
        val start: PlayerStart? = null,
        val details: TitleDetails? = null,
        val home: HomeResume? = null,
        val group: String? = null,
    ) : Video()

    class Download(
        val storageId: String,
        val id: Int,
        val server: PlexServer?,
    ) : Video()

    class Extra(
        val server: PlexServer,
        val id: String,
    ) : Video()
}

class QuestApplication : MediaApplication() {
    internal var video by mutableStateOf<Video?>(null)
    internal var chooseVersion by mutableStateOf<String?>(null)
    internal var advance by mutableStateOf<String?>(null)

    override fun onCreate() {
        super.onCreate()
        SingletonImageLoader.setSafe { context ->
            ImageLoader
                .Builder(context)
                .components {
                    add(
                        OkHttpNetworkFetcherFactory(callFactory = {
                            Call.Factory { request ->
                                artworkServer?.takeIf { it.ownsArtwork(request.url) }?.calls?.newCall(request)
                                    ?: throw IOException("Plex is not connected")
                            }
                        }),
                    )
                }.build()
        }
    }

    override fun onSignOut() {
        artworkServer = null
        video = null
        chooseVersion = null
        advance = null
    }
}
