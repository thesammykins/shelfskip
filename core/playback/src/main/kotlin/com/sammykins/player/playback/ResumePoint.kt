package com.sammykins.player.playback

/** Where Play picks up after a pause: a little earlier, but never before the last place someone chose. */
internal class ResumePoint(
    private var chosenMs: Long,
) {
    fun chose(positionMs: Long) {
        chosenMs = positionMs
    }

    fun after(
        pausedMs: Long,
        rewindMs: Long,
    ): Long? = (pausedMs - rewindMs).coerceAtLeast(chosenMs).takeIf { it < pausedMs }
}
