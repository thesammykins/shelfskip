package com.sammykins.player.feature.player

import android.os.SystemClock

/** When someone last used a remote, the screen or a media control. Each episode opens a new player, so this outlives them. */
object LastInput {
    private var at = SystemClock.elapsedRealtime()
    internal val idleMs get() = SystemClock.elapsedRealtime() - at

    fun note() {
        at = SystemClock.elapsedRealtime()
    }
}
