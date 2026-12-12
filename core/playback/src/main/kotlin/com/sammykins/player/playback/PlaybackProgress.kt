package com.sammykins.player.playback

import android.content.Context
import kotlin.math.abs

/** Progress this box holds that Plex hasn't received, recorded at [atMs] on the box's clock. */
sealed interface Unsent {
    val atMs: Long

    data class Position(
        val ms: Long,
        override val atMs: Long,
    ) : Unsent

    /** Past 90%, where Plex counts a title watched. */
    data class Watched(
        override val atMs: Long,
    ) : Unsent
}

/** What Plex holds for a title: its bookmark, and when anyone last reported viewing it (null if never). */
data class RemoteProgress(
    val offsetMs: Long,
    val lastViewedAtMs: Long?,
)

/**
 * The bookmark journal for one server's titles. It survives a killed process, so whoever connects next
 * sends what it holds. Call on an I/O thread. Positions use milliseconds.
 */
class PlaybackProgress(
    context: Context,
    serverId: String,
) {
    private val store = context.getSharedPreferences("playback-progress", Context.MODE_PRIVATE)
    private val prefix = "${serverId.length}:$serverId"

    init {
        // The first journal kept ":pending" and ":known" offsets without a time, so any viewing on Plex wins.
        synchronized(LOCK) {
            val old =
                store.all.keys.filter {
                    it.startsWith(prefix) &&
                        (it.endsWith(":pending") || it.endsWith(":known"))
                }
            if (old.isNotEmpty()) {
                val edit = store.edit()
                for (key in old) {
                    val title = key.substringBeforeLast(':')
                    if (key.endsWith(":pending")) {
                        edit.putLong("$title$POSITION", store.getLong(key, 0)).putLong("$title$AT", 0)
                    } else if (!store.contains("$title:pending")) {
                        edit.putLong("$title$POSITION", store.getLong(key, 0))
                    }
                    edit.remove(key)
                }
                check(edit.commit())
            }
        }
    }

    /** Where this box last left [titleId], or [fallback] when it never played it. */
    fun resumePosition(
        titleId: String,
        fallback: Long,
    ): Long =
        when (val position = store.getLong("$prefix$titleId$POSITION", -2)) {
            -2L -> fallback
            WATCHED -> 0
            else -> position
        }

    /** Whether this box last left [titleId] finished, or null when it never played it. */
    fun finished(titleId: String): Boolean? =
        when (store.getLong("$prefix$titleId$POSITION", -2)) {
            -2L -> null
            WATCHED -> true
            else -> false
        }

    /** Records where [titleId] stands now, for the next [sync] to send. */
    fun checkpoint(
        titleId: String,
        positionMs: Long,
        durationMs: Long,
        recordedAt: Long = System.currentTimeMillis(),
    ) {
        require(positionMs in 0..durationMs)
        val position = if (positionMs >= durationMs - durationMs / 10) WATCHED else positionMs
        synchronized(LOCK) {
            // Leaving the player pauses, stops and tears down a few milliseconds apart, and Plex counts each
            // finish, so a place within a second of what Plex already has isn't sent again.
            val key = "$prefix$titleId"
            if (recordedAt <= store.getLong("$key$MANUAL", -1)) return
            val known = store.getLong("$key$POSITION", -2)
            val same = known == position || (known >= 0 && position >= 0 && abs(known - position) < 1_000)
            if (same && !store.contains("$key$AT")) return
            check(
                store
                    .edit()
                    .putLong("$key$POSITION", position)
                    .putLong("$key$AT", recordedAt)
                    .remove("$key$MANUAL")
                    .commit(),
            )
        }
    }

    /** Serialize the Plex write with sync. A refusal leaves the bookmark intact. The player's
     * channel may still hold an older pause, even after the player has closed. */
    fun changeWatched(write: () -> List<String>) {
        synchronized(LOCK) {
            val ids = write()
            val now = System.currentTimeMillis()
            val edit = store.edit()
            for (id in ids) {
                val key = "$prefix$id"
                edit
                    .putLong("$key$POSITION", 0)
                    .putLong("$key$MANUAL", now)
                    .remove("$key$AT")
                    .remove("$key$SEEN")
            }
            check(edit.commit())
        }
    }

    /** Titles with progress Plex hasn't received. */
    fun unsent(): List<String> =
        store.all.keys
            .filter { it.startsWith(prefix) && it.endsWith(AT) }
            .map { it.removePrefix(prefix).removeSuffix(AT) }

    /**
     * Sends [titleId]'s unsent progress unless someone else reported viewing it later. Plex stamps each report,
     * so a stamp other than the one after this box's last send, and later than this box's progress, wins.
     * [read] and [send] may throw; then the progress stays for the next sync. Returns whether it sent, or
     * null when Plex already has everything.
     */
    fun sync(
        titleId: String,
        read: () -> RemoteProgress,
        send: (Unsent) -> Unit,
    ): Boolean? =
        synchronized(LOCK) {
            val key = "$prefix$titleId"
            if (!store.contains("$key$AT")) return null
            val at = store.getLong("$key$AT", 0)
            val position = store.getLong("$key$POSITION", 0)
            val remote = read()
            val seen = if (store.contains("$key$SEEN")) store.getLong("$key$SEEN", 0) else null
            val stamp = remote.lastViewedAtMs
            val newer = stamp != null && stamp != seen && stamp > at
            val after =
                if (newer) {
                    remote
                } else {
                    send(if (position == WATCHED) Unsent.Watched(at) else Unsent.Position(position, at))
                    read()
                }
            check(
                store
                    .edit()
                    .putLong("$key$POSITION", if (newer || position != WATCHED) after.offsetMs else WATCHED)
                    .apply { after.lastViewedAtMs?.let { putLong("$key$SEEN", it) } ?: remove("$key$SEEN") }
                    .remove("$key$AT")
                    .commit(),
            )
            !newer
        }

    private companion object {
        /** One journal file, written by the player and by whoever drains it on connect. */
        val LOCK = Any()
        const val POSITION = ":position"
        const val AT = ":at"
        const val MANUAL = ":manual"
        const val SEEN = ":seen"
        const val WATCHED = -1L
    }
}
