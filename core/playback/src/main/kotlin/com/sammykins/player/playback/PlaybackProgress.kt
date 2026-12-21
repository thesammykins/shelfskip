package com.sammykins.player.playback

import android.content.Context
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** Progress this box holds that Plex hasn't received, recorded at [atMs] on the box's clock. */
sealed interface Unsent {
    val atMs: Long

    data class Position(
        val ms: Long,
        override val atMs: Long,
    ) : Unsent

    /** Playback reached this copy's completion point. */
    data class Watched(
        override val atMs: Long,
        val playCount: Long,
    ) : Unsent
}

/** What Plex holds for a title: its bookmark, and when anyone last reported viewing it (null if never). */
data class RemoteProgress(
    val offsetMs: Long,
    val lastViewedAtMs: Long?,
    val guid: String? = null,
    val watched: Boolean = false,
    val playCount: Int = 0,
    val completionMs: Long? = null,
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
    private val jellyfin = serverId.startsWith("jellyfin_")
    private val syncLock = syncLocks.computeIfAbsent(prefix) { Any() }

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
                if (!edit.commit()) Log.w("Bookmarks", "Could not persist migrated progress")
            }
        }
    }

    /** Where this box last left [titleId], or [fallback] when it never played it. */
    fun resumePosition(
        titleId: String,
        fallback: Long,
        guid: String? = null,
        downloadedAtMs: Long = 0,
    ): Long =
        when (val position = localPosition(titleId, guid, downloadedAtMs)) {
            -2L -> fallback
            WATCHED -> 0
            else -> position
        }

    /** Whether this box last left [titleId] finished, or null when it never played it. */
    fun finished(
        titleId: String,
        guid: String? = null,
        downloadedAtMs: Long = 0,
    ): Boolean? =
        when (localPosition(titleId, guid, downloadedAtMs)) {
            -2L -> null
            WATCHED -> true
            else -> false
        }

    private fun localPosition(
        titleId: String,
        guid: String?,
        downloadedAtMs: Long,
    ): Long =
        synchronized(LOCK) {
            val key = "$prefix$titleId"
            val saved = store.getString("$key$GUID", null)
            // Before GUIDs, a pending offline pause can only belong to an existing file, never a
            // later replacement. Use it locally without assigning it a GUID or sending it to Plex.
            val legacy =
                saved == null && !store.contains("$key$LATEST") && downloadedAtMs in 1..store.getLong("$key$AT", -1)
            if (saved != guid && !legacy && !store.contains("$key$MANUAL")) -2L else store.getLong("$key$POSITION", -2)
        }

    // Pause, stop and teardown can all record the same finish while Plex is replying. Keep the
    // start of that uninterrupted bookmark for acknowledgement and its latest time for conflicts.
    private data class Pending(
        val since: Long,
        val at: Long,
        val position: Long,
        val guid: String?,
    )

    private fun pending(key: String): Pending? {
        val since = store.getLong("$key$AT", -1)
        if (since < 0) return null
        return Pending(
            since,
            store.getLong("$key$LATEST", since),
            store.getLong("$key$POSITION", 0),
            store.getString("$key$GUID", null),
        )
    }

    // A rewatch can begin before the previous finish reaches the server.
    private fun finishes(key: String): Long =
        store.getLong("$key$FINISHES", if (pending(key)?.position == WATCHED) 1 else 0)

    /** A fresh online read must not rewind an offline pause that is still being sent. */
    fun pendingPosition(
        titleId: String,
        remote: RemoteProgress,
    ): Long? =
        synchronized(LOCK) {
            val key = "$prefix$titleId"
            val local = pending(key) ?: return null
            if (local.guid != remote.guid || newer(key, remote, local.at)) return null
            local.position.coerceAtLeast(0)
        }

    private fun newer(
        key: String,
        remote: RemoteProgress,
        at: Long,
    ): Boolean {
        val stamp = remote.lastViewedAtMs ?: return false
        if (stamp <= at) return false
        if (stamp != store.getLong("$key$SEEN", -1)) return true
        val echoes = store.getStringSet("$key$ECHO", null) ?: return false
        return remote.offsetMs.toString() !in echoes
    }

    private fun samePlace(
        a: Long,
        b: Long,
    ) = a == b || (a >= 0 && b >= 0 && abs(a - b) < 1_000)

    /** Records where [titleId] stands now, for the next [sync] to send. */
    fun checkpoint(
        titleId: String,
        positionMs: Long,
        durationMs: Long,
        recordedAt: Long = System.currentTimeMillis(),
        guid: String? = null,
        sessionPlayCount: Int? = null,
        completionMs: Long? = null,
    ) {
        require(positionMs in 0..durationMs)
        synchronized(LOCK) {
            val key = "$prefix$titleId"
            if (recordedAt <= store.getLong("$key$MANUAL", -1)) return
            if (recordedAt < store.getLong("$key$LATEST", store.getLong("$key$AT", -1))) return
            if (sessionPlayCount != null) reporting[key] = this else reporting.remove(key)
            val changed = store.getString("$key$GUID", null) != guid
            // Older downloads have no rule. Reuse the one recovered on sync so a subsequent
            // teardown at the same position doesn't start a second finish.
            val finish =
                when {
                    jellyfin -> durationMs - durationMs / 10
                    completionMs != null -> completionMs
                    changed -> durationMs
                    else -> store.getLong("$key$RECOVERED", durationMs).takeIf { it in 1..durationMs } ?: durationMs
                }
            val position = if (positionMs >= finish) WATCHED else positionMs
            val same = !changed && samePlace(store.getLong("$key$POSITION", -2), position)
            // Repeated end/stop events must not outrank a later rewatch on another device.
            if (same && (position == WATCHED || !store.contains("$key$AT"))) return
            val edit =
                store
                    .edit()
                    .putString("$key$GUID", guid)
                    .putLong("$key$POSITION", position)
                    .putLong("$key$LATEST", recordedAt)
                    .remove("$key$MANUAL")
            if (!same) edit.putLong("$key$AT", recordedAt)
            val outstanding = if (changed) 0L else finishes(key)
            edit.putLong("$key$FINISHES", outstanding + if (!same && position == WATCHED) 1 else 0)
            if (changed) edit.remove("$key$SEEN").remove("$key$ECHO").remove("$key$TARGET")
            if (changed || completionMs != null) edit.remove("$key$RECOVERED")
            // A lost session reply may already have counted this finish on the server.
            if (sessionPlayCount != null && position == WATCHED && outstanding == 0L) {
                edit.putLong("$key$TARGET", sessionPlayCount + 1L)
            }
            if (!edit.commit()) Log.w("Bookmarks", "Could not persist playback position")
        }
    }

    /** Session reports own these checkpoints until stop. A failed stop or process death leaves them for sync. */
    fun endSession(
        titleId: String,
        delivered: Boolean,
    ) {
        synchronized(LOCK) {
            val key = "$prefix$titleId"
            if (reporting[key] !== this) return
            reporting.remove(key)
            val acknowledged = if (store.getLong("$key$POSITION", -2) == WATCHED) 1L else 0L
            if (delivered && finishes(key) == acknowledged) {
                val edit =
                    store
                        .edit()
                        .remove("$key$AT")
                        .remove("$key$TARGET")
                        .remove("$key$FINISHES")
                if (!edit.commit()) Log.w("Bookmarks", "Could not persist session acknowledgement")
            }
        }
    }

    /** Serialize the Plex write with sync. A refusal leaves the bookmark intact. The player's
     * channel may still hold an older pause, even after the player has closed. */
    fun changeWatched(
        watched: Boolean,
        write: () -> List<String>,
    ) {
        synchronized(syncLock) {
            val ids = write()
            synchronized(LOCK) {
                val now = System.currentTimeMillis()
                val edit = store.edit()
                for (id in ids) {
                    val key = "$prefix$id"
                    reporting.remove(key)
                    edit
                        .putLong("$key$POSITION", if (watched) WATCHED else 0)
                        .putLong("$key$MANUAL", now)
                        .remove("$key$FINISHES")
                        .remove("$key$TARGET")
                        .remove("$key$AT")
                        .remove("$key$LATEST")
                        .remove("$key$RECOVERED")
                        .remove("$key$SEEN")
                        .remove("$key$GUID")
                        .remove("$key$ECHO")
                }
                if (!edit.commit()) Log.w("Bookmarks", "Could not persist watched change")
            }
        }
    }

    /** A live session reports its own progress. */
    fun unsent(): List<String> =
        store.all.keys
            .filter { it.startsWith(prefix) && it.endsWith(AT) }
            .filterNot { synchronized(LOCK) { it.removeSuffix(AT) in reporting } }
            .map { it.removePrefix(prefix).removeSuffix(AT) }

    /**
     * Sends [titleId]'s unsent progress unless someone else reported viewing it later. Plex stamps each report,
     * so a stamp other than the one after this box's last send, and later than this box's progress, wins.
     * A queued pause expires if playback has written a newer checkpoint than [throughMs].
     * [read] and [send] may throw; then the progress stays for the next sync. Returns whether it sent, or
     * null when there is no pending change or a write is still awaiting confirmation.
     */
    fun sync(
        titleId: String,
        read: () -> RemoteProgress,
        throughMs: Long = Long.MAX_VALUE,
        countOnStart: Boolean = false,
        send: (Unsent) -> Unit,
    ): Boolean? =
        synchronized(syncLock) {
            val key = "$prefix$titleId"
            val checkpoint =
                synchronized(LOCK) {
                    if (key in reporting) return null
                    pending(key)
                } ?: return null
            val (since, at, saved, guid) = checkpoint
            if (at > throughMs) return null
            var remote = read()
            // A legacy checkpoint has no GUID. Keep it locally rather than guessing a new owner.
            if (guid != remote.guid) return null
            var newer = newer(key, remote, at)
            var position = saved
            // Promote a recovered position through the same durable count/ack path as a live finish.
            val finish = remote.completionMs
            if (!newer && finish != null && saved >= finish) {
                synchronized(LOCK) {
                    if (pending(key) != checkpoint) return null
                    val edit =
                        store
                            .edit()
                            .putLong("$key$RECOVERED", finish)
                            .putLong("$key$POSITION", WATCHED)
                            .putLong("$key$FINISHES", finishes(key) + 1)
                    if (!edit.commit()) return null
                    position = WATCHED
                }
            }
            while (true) {
                // Persist the expected count before a non-idempotent scrobble. If the server applied
                // it but the reply was lost, the next read acknowledges that finish without another write.
                val target =
                    synchronized(LOCK) {
                        if (pending(key)?.since != since || pending(key)?.guid != guid) return null
                        if (finishes(key) == 0L) break
                        val attempted = store.getLong("$key$TARGET", -1)
                        if (attempted >= 0) {
                            attempted
                        } else {
                            if (newer) break
                            val count = remote.playCount + 1L
                            if (!store.edit().putLong("$key$TARGET", count).commit()) return null
                            count
                        }
                    }
                // Jellyfin can count a session at start, before it receives the finish.
                if (remote.playCount < target || (countOnStart && !remote.watched)) {
                    if (newer) break
                    send(Unsent.Watched(at, maxOf(target, remote.playCount.toLong())))
                    remote = read()
                    if (remote.guid != guid || remote.playCount < target ||
                        (countOnStart && !remote.watched)
                    ) {
                        return null
                    }
                } else if (newer && remote.offsetMs != 0L) {
                    break
                }
                synchronized(LOCK) {
                    if (pending(key)?.guid != guid) return null
                    val edit = store.edit().remove("$key$TARGET").putLong("$key$FINISHES", finishes(key) - 1)
                    remote.lastViewedAtMs?.let {
                        edit.putLong("$key$SEEN", it).putStringSet("$key$ECHO", setOf("0"))
                    }
                    if (!edit.commit()) return null
                }
                newer = false
            }
            val after =
                if (newer || position == WATCHED) {
                    remote
                } else {
                    send(Unsent.Position(position, at))
                    read()
                }
            synchronized(LOCK) {
                val local = pending(key) ?: return null
                if (local.guid != guid || after.guid != guid) return null
                // Plex can publish a timestamp before its offsets. Retain every delayed echo
                // for that stamp, even across retries and a process restart.
                val edit = store.edit()
                val stamp = after.lastViewedAtMs
                if (!newer && stamp != null) {
                    val previous =
                        if (stamp ==
                            store.getLong("$key$SEEN", -1)
                        ) {
                            store.getStringSet("$key$ECHO", null).orEmpty()
                        } else {
                            emptySet()
                        }
                    val echoes = previous + position.coerceAtLeast(0).toString() + after.offsetMs.toString()
                    edit.putLong("$key$SEEN", stamp).putStringSet("$key$ECHO", echoes)
                }
                val current = local.since == since && samePlace(local.position, position) && (!newer || local.at == at)
                val confirmed = newer || position == WATCHED || after.offsetMs == position
                if (current && confirmed) {
                    if (newer) {
                        edit
                            .putLong(
                                "$key$POSITION",
                                if (after.watched &&
                                    after.offsetMs == 0L
                                ) {
                                    WATCHED
                                } else {
                                    after.offsetMs
                                },
                            ).remove("$key$TARGET")
                            .remove("$key$FINISHES")
                    }
                    edit.remove("$key$AT")
                }
                if (!edit.commit()) Log.w("Bookmarks", "Could not persist progress acknowledgement")
                if (!confirmed) return null
            }
            !newer
        }

    companion object {
        /** Read the same length-prefixed viewer keys used by the journal, even after file deletion. */
        fun pendingServers(context: Context): Set<String> =
            context
                .getSharedPreferences(
                    "playback-progress",
                    Context.MODE_PRIVATE,
                ).all.keys
                .mapNotNullTo(mutableSetOf()) { key ->
                    if (!key.endsWith(AT)) return@mapNotNullTo null
                    if (synchronized(LOCK) { key.removeSuffix(AT) in reporting }) return@mapNotNullTo null
                    val length = key.substringBefore(':').toIntOrNull() ?: return@mapNotNullTo null
                    val rest = key.substringAfter(':').removeSuffix(AT)
                    if (length in 1 until rest.length) rest.take(length) else null
                }

        /** One journal file, written by the player and by whoever drains it on connect. */
        private val LOCK = Any()
        private val reporting = mutableMapOf<String, PlaybackProgress>()
        private val syncLocks = ConcurrentHashMap<String, Any>()
        private const val LATEST = ":latest"
        private const val RECOVERED = ":recoveredCompletion"
        private const val FINISHES = ":finishes"
        private const val TARGET = ":target"
        private const val POSITION = ":position"
        private const val AT = ":at"
        private const val MANUAL = ":manual"
        private const val SEEN = ":seen"
        private const val GUID = ":guid"
        private const val ECHO = ":echo"
        private const val WATCHED = -1L
    }
}
