package com.sammykins.player.feature.player

/** Holding an arrow speeds up: 10 seconds a step, then 30, then a minute. */
internal fun scrubStep(repeats: Int) =
    when {
        repeats < 4 -> 10_000L
        repeats < 12 -> 30_000L
        else -> 60_000L
    }

/**
 * Left and Right while the controls are hidden. A press moves the film straight away. Holding the key
 * only moves the aim, so the server isn't asked for every step, and letting go moves the film there.
 */
internal class ArrowSkip(
    private val now: () -> Long,
    private val seek: (Long) -> Unit,
) {
    private var aim: Long? = null
    private var film = 0L

    /** Returns where the film was, or was aimed, and where it is aimed now. */
    fun press(
        forward: Boolean,
        repeats: Int,
        duration: Long,
    ): Pair<Long, Long> {
        val from = aim.takeIf { repeats > 0 } ?: now()
        val step = scrubStep(repeats)
        val to = (from + if (forward) step else -step).coerceIn(0, duration)
        aim = to
        if (repeats == 0) move(to)
        return from to to
    }

    fun release() {
        aim?.let { if (it != film) move(it) }
        aim = null
    }

    private fun move(to: Long) {
        film = to
        seek(to)
    }
}
