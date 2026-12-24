package com.sammykins.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sammykins.player.core.tvhome.TvHome
import com.sammykins.player.feature.onboarding.savedJellyfin
import com.sammykins.player.jellyfin.Tuners
import com.sammykins.player.shared.MediaApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

class PlayerApplication : MediaApplication() {
    val tvHome: TvHome by lazy { TvHome(this) }

    internal val tuners by lazy { Tuners(File(noBackupFilesDir, "tuners")) }

    internal var playback by mutableStateOf<TouchPlayback?>(null)

    override fun onCreate() {
        super.onCreate()
        watchBookmarks()
        CoroutineScope(Dispatchers.IO).launch { tuners.finish(::savedJellyfin) }
    }

    override fun onSignOut() {
        playback = null
        tvHome.connect(null)
    }
}
