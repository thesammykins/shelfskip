package com.sammykins.player.feature.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.sammykins.player.model.Programme
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.floor

/** A stretch of a channel's row. Without a [show] nothing is listed now, but the channel can still be watched. */
internal data class Block(
    val show: Programme<*>?,
    val start: Instant,
    val end: Instant,
) {
    val id get() = show?.id.orEmpty()
}

internal fun Instant.halfHour(): Instant {
    val local = atZone(ZoneId.systemDefault()).truncatedTo(ChronoUnit.MINUTES)
    return local.minusMinutes(local.minute % 30L).toInstant()
}

/** What is still to watch, in order. A listing that overlaps the next one stops where that begins. */
internal fun List<Programme<*>>.blocks(
    now: Instant,
    until: Instant,
): List<Block> {
    val line = distinctBy { it.id }.sortedBy { it.start }
    val rest =
        line
            .mapIndexed {
                i,
                show,
                ->
                Block(show, show.start, minOf(show.end, line.getOrNull(i + 1)?.start ?: show.end))
            }.filter { it.end > now && it.end > it.start }
    if (rest.any { it.start <= now }) return rest
    return listOf(Block(null, now.halfHour(), rest.firstOrNull()?.start ?: until)) + rest
}

/** Where the viewer is in the guide: the stretch of time every row shows, and the block a remote is on. */
internal class GuidePlace(
    now: Instant,
) {
    private val origin = now.halfHour()

    /** The left edge, in minutes from when the guide first opened. */
    var x by mutableFloatStateOf(0f)

    /** Where the left edge is gliding to. */
    var goal by mutableStateOf<Float?>(null)
    private var least = 0f
    private var most = 0f
    private var span = 120f

    var station by mutableIntStateOf(0)
        private set
    private var show by mutableStateOf<String?>(null)

    /** The time that Up and Down keep to. Null once the viewer moves to the channels themselves. */
    private var at by mutableStateOf<Instant?>(now)

    /** A tap has opened this short programme to show its name. */
    var opened by mutableStateOf(false)
        private set

    /** Counts moves, so each one takes focus even when it ends where it began. */
    var asked by mutableIntStateOf(0)
        private set

    /** Whether the guide, not the menu or the buttons above it, holds focus. */
    var active = false

    private val aim get() = goal ?: x

    /** Whether the guide has moved on from now. */
    val ahead get() = aim > least + 0.5f
    val from: Instant get() = time(aim)

    fun minutes(time: Instant) = Duration.between(origin, time).toMillis() / 60_000f

    private fun time(minutes: Float): Instant = origin.plusMillis((minutes * 60_000).toLong())

    /** The guide starts at the current half hour and stops at [end], showing [span] minutes at once. */
    fun fit(
        now: Instant,
        end: Instant,
        span: Float,
    ) {
        this.span = span
        least = minutes(now.halfHour())
        most = (minutes(end) - span).coerceAtLeast(least)
        x = x.coerceIn(least, most)
        goal = goal?.coerceIn(least, most)
    }

    fun drag(minutes: Float): Float {
        val before = x
        x = (before + minutes).coerceIn(least, most)
        return x - before
    }

    /** The block to focus in this station's row, or null for the channel itself. */
    fun block(
        blocks: List<Block>,
        now: Instant,
    ): Block? {
        val time = maxOf(at ?: return null, now)
        return blocks.find { it.id == show } ?: blocks.firstOrNull { it.end > time && it.start < time(aim + span) }
    }

    /** Left or Right. False when the viewer leaves the guide. */
    fun along(
        forward: Boolean,
        blocks: List<Block>,
        now: Instant,
    ): Boolean {
        val current = block(blocks, now)
        val next = blocks.getOrNull(blocks.indexOf(current) + if (forward) 1 else -1)
        when {
            current == null && !forward -> {
                at = null
                return false
            }

            current == null -> {
                at = maxOf(now, from)
                show = null
            }

            next != null -> {
                stand(station, next, now)
                reveal(next, !forward)
            }

            !forward -> {
                stand(station, null, now)
            }
        }
        asked++
        return true
    }

    /** Up or Down to [row], staying at the same time. */
    fun across(
        row: Int,
        blocks: List<Block>,
        now: Instant,
    ) {
        station = row
        show = null
        opened = false
        block(blocks, now)?.let { reveal(it, false) }
        asked++
    }

    /** Into the guide from above. */
    fun enter(
        row: Int,
        now: Instant,
    ) {
        active = true
        station = row
        show = null
        at = maxOf(now, from)
        asked++
    }

    fun stand(
        row: Int,
        block: Block?,
        now: Instant,
    ) {
        station = row
        show = block?.id
        at = block?.let { maxOf(now, it.start) }
        opened = false
    }

    fun open(
        row: Int,
        block: Block,
        now: Instant,
    ) {
        stand(row, block, now)
        opened = true
    }

    fun jump(
        time: Instant,
        now: Instant,
    ) {
        goal = minutes(time).coerceIn(least, most)
        show = null
        at = maxOf(now, time)
        opened = false
    }

    fun back(now: Instant) {
        jump(now.halfHour(), now)
        asked++
    }

    private fun reveal(
        block: Block,
        back: Boolean,
    ) {
        val start = minutes(block.start).coerceAtLeast(least)
        val past = start < aim && (back || minutes(block.end) <= aim + 15)
        if (past || start >= aim + span - 45) goal = (floor(start / 30) * 30).coerceIn(least, most)
    }
}
