package com.sammykins.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sammykins.player.core.tvhome.TvHome
import com.sammykins.player.shared.MediaApplication

class PlayerApplication : MediaApplication() {
    val tvHome: TvHome by lazy { TvHome(this) }

    internal var playback by mutableStateOf<TouchPlayback?>(null)

    override fun onCreate() {
        super.onCreate()
        watchBookmarks()
    }

    override fun onSignOut() {
        playback = null
        tvHome.connect(null)
    }
}
