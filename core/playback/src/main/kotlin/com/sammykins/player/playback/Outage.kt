package com.sammykins.player.playback

/** How far ahead to read. The byte limit below usually stops a high bitrate film first. */
internal const val BUFFER_AHEAD_MS = 5 * 60_000

/** How much film to hold, in millions of bytes. Media3 keeps it on the Java heap. */
enum class BufferSize(
    private val mb: Int,
) {
    Small(64),

    /** Holds the 144 MB that Media3 chose for itself in every release before this setting. */
    Medium(145),
    Large(250),
    ;

    val bytes get() = mb * 1_000_000
    val short get() = "$mb MB"

    /** With what it holds at two common bitrates, for a settings row. */
    val label get() =
        "$short · about ${duration(mb * 8 / 20)} at 20 Mbps, or ${duration(mb * 8 / 80)} of 4K at 80 Mbps"

    private fun duration(seconds: Int) = if (seconds < 60) "$seconds s" else "${seconds / 60} min ${seconds % 60} s"

    companion object {
        /** No more than 55% of the app's heap, which leaves [Medium] on the smallest supported TV box. */
        fun offered(maxHeap: Long = Runtime.getRuntime().maxMemory()) =
            entries.filter { it.bytes <= maxHeap * 11 / 20 }.ifEmpty { listOf(Small) }

        /** The viewer's choice, or the largest this device can hold. */
        fun of(
            saved: BufferSize?,
            maxHeap: Long = Runtime.getRuntime().maxMemory(),
        ) = offered(maxHeap).let { sizes -> saved?.takeIf { it in sizes } ?: sizes.last() }
    }
}

/** 62 tries add up to 5 minutes of waiting, plus however long each request takes to fail. */
private const val OUTAGE_TRIES = 62

/** The wait before try [errorCount] + 1 while a server is away, or null to give up. */
internal fun outageRetryMs(errorCount: Int): Long? =
    if (errorCount > OUTAGE_TRIES) null else minOf(errorCount, 5) * 1_000L
