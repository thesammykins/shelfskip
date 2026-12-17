package com.sammykins.quest

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import com.sammykins.player.feature.player.HomeResume
import com.sammykins.player.feature.player.PlaybackRemote
import com.sammykins.player.feature.player.PlayerStart
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.plex.PlexServer
import com.sammykins.player.shared.MediaApplication

/** Requests stay in this process. A restored task after process death must go through sign-in again. */
internal sealed class Video : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
    var resumeOnAttach = false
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
    internal var library: LibrarySession? = null
    private var request by mutableStateOf<Video?>(null)
    internal var video: Video?
        get() = request
        set(value) {
            if (request === value) return
            request?.viewModelStore?.clear()
            cinema?.browsing = false
            request = value
        }
    internal var cinema by mutableStateOf<CinemaSession?>(null)
    internal var linkCode by mutableStateOf<String?>(null)
    internal var chooseVersion by mutableStateOf<String?>(null)
    internal var advance by mutableStateOf<String?>(null)

    internal fun closeLibrary() {
        video = null
        library?.viewModelStore?.clear()
        library = null
    }

    override fun onSignOut() {
        linkCode = null
        artworkServer = null
        video = null
        chooseVersion = null
        advance = null
    }
}
