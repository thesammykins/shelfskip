package com.sammykins.player

import com.sammykins.player.core.tvhome.TvHome
import com.sammykins.player.shared.MediaApplication

class PlayerApplication : MediaApplication() {
    val tvHome: TvHome by lazy { TvHome(this) }

    override fun onSignOut() = tvHome.connect(null)
}
