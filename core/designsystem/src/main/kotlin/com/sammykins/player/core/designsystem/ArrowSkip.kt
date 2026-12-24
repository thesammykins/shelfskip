package com.sammykins.player.core.designsystem

/** Holding an arrow speeds up: the [first] skip a few times, then 30 seconds a step, then a minute. */
fun scrubStep(
    repeats: Int,
    first: Long = 10_000L,
) = when {
    repeats < 4 -> first
    repeats < 12 -> 30_000L
    else -> 60_000L
}

/**
 * Left and Right while the controls are hidden. A press moves the film straight away. Holding the key
 * only moves the aim, so the server isn't asked for every step, and letting go moves the film there.
 */
class ArrowSkip(
    private val now: () -> Long,
    private val seek: (Long) -> Unit,
) {
    private var aim: Long? = null
    private var film = 0L

    /** [within] is the part of the film or broadcast that can play. Returns where the film was, or was aimed, and where it is aimed now. */
    fun press(
        forward: Boolean,
        repeats: Int,
        within: LongRange,
        first: Long = 10_000L,
    ): Pair<Long, Long> {
        val from = aim.takeIf { repeats > 0 } ?: now()
        val step = scrubStep(repeats, first)
        val to = (from + if (forward) step else -step).coerceIn(within)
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
