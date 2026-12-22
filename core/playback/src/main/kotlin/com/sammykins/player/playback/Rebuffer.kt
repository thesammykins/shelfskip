package com.sammykins.player.playback

import java.util.concurrent.atomic.AtomicLong

/** One uninterrupted stall. The loader counts bytes; the player samples them on the main thread. */
class Rebuffer internal constructor(
    private var startMs: Long,
) {
    private val bytes = AtomicLong()

    internal fun read(count: Int) {
        bytes.addAndGet(count.toLong())
    }

    internal fun windowKbps(nowMs: Long): Long {
        val elapsed = nowMs - startMs
        startMs = nowMs
        return bytes.getAndSet(0) * 8 / elapsed
    }

    class Measurement internal constructor(
        val stall: Rebuffer,
        val firstKbps: Long,
        val secondKbps: Long,
    )
}

/** Two complete windows. A short recovery can separate them, but playing time never enters either rate. */
internal class StallWindows {
    private var first: Pair<Long, Long>? = null

    fun clear() {
        first = null
    }

    fun sample(
        stall: Rebuffer,
        nowMs: Long,
    ): Rebuffer.Measurement? {
        val rate = stall.windowKbps(nowMs)
        val previous = first
        if (previous == null || nowMs - previous.first > 30_000) {
            first = nowMs to rate
            return null
        }
        clear()
        return Rebuffer.Measurement(stall, previous.second, rate)
    }
}

/** Completed HLS media loads, including request latency. Never count a playlist as spare capacity. */
internal class SegmentRates {
    private val recent = ArrayDeque<Pair<Long, Long>>()

    fun clear() = recent.clear()

    fun record(
        atMs: Long,
        bytes: Long,
        elapsedMs: Long,
    ) {
        if (elapsedMs <= 0 || bytes < 128 * 1024) return
        if (recent.size == 3) recent.removeFirst()
        recent.addLast(atMs to bytes * 8 / elapsedMs)
    }

    fun fits(
        kbps: Int,
        nowMs: Long,
    ) = recent.size == 3 && recent.all { (at, rate) -> nowMs - at in 0..60_000 && rate * 4 / 5 >= kbps }
}
