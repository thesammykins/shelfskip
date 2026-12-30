package com.sammykins.player.playback

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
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
    /** The GUID of every copy a write to this title also stamps, by title ID. */
    val copies: Map<String, String?> = emptyMap(),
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
    ): Long? = pendingProgress(titleId, remote)?.let { (it as? Unsent.Position)?.ms ?: 0 }

    fun pendingProgress(
        titleId: String,
        remote: RemoteProgress,
    ): Unsent? =
        synchronized(LOCK) {
            val key = "$prefix$titleId"
            val local = pending(key) ?: return null
            if (local.guid != remote.guid) return null
            if (newer(key, remote, local.at)) {
                // Plex may have counted our finish before we could send the later rewatch.
                val target = store.getLong("$key$TARGET", -1)
                if (jellyfin || target <= 0 || conflictsWithFinish(key, remote, target)) return null
            }
            if (local.position == WATCHED) {
                Unsent.Watched(local.at, finishes(key))
            } else {
                Unsent.Position(local.position.coerceAtLeast(0), local.at)
            }
        }

    private fun conflictsWithFinish(
        key: String,
        remote: RemoteProgress,
        target: Long,
    ): Boolean {
        if (remote.offsetMs != 0L || remote.playCount.toLong() != target) return true
        val stamp = remote.lastViewedAtMs ?: return false
        if (stamp <= store.getLong("$key$ATTEMPT", -1)) return false
        // A parallel Resume can read the write before the sender gets its reply. Plex stamps in seconds.
        val started = synchronized(LOCK) { sendingFinish[key] } ?: return true
        return stamp !in started..System.currentTimeMillis()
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

    /** When this box last watched each other copy of [titleId] it hasn't sent yet, by journal key. */
    private fun unsentCopies(
        titleId: String,
        remote: RemoteProgress,
    ): Map<String, Long> =
        buildMap {
            for ((id, guid) in remote.copies - titleId) {
                pending("$prefix$id")?.takeIf { it.guid == guid }?.let { put("$prefix$id", it.at) }
            }
        }

    /** Keeps this box's own write from passing as another device's, for [key] and copies watched after [at]. */
    private fun SharedPreferences.Editor.recordStamp(
        key: String,
        at: Long,
        copies: Map<String, Long>,
        stamp: Long,
        echoes: Set<String>,
    ) {
        for (each in copies.filterValues { it > at }.keys + key) {
            putLong("$each$SEEN", stamp).putStringSet("$each$ECHO", echoes)
        }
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
            val starting = sessionPlayCount != null && reporting[key] !== this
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
            // Sync can replace the local finish with another device's pause before teardown.
            if (!changed && position == WATCHED && store.contains("$key$ENDED")) return
            val same = !changed && samePlace(store.getLong("$key$POSITION", -2), position)
            // Repeated end/stop events must not outrank a later rewatch on another device.
            if (same && !starting && (position == WATCHED || !store.contains("$key$AT"))) return
            val edit =
                store
                    .edit()
                    .putString("$key$GUID", guid)
                    .putLong("$key$POSITION", position)
                    .putLong("$key$LATEST", recordedAt)
                    .remove("$key$MANUAL")
            if (position == WATCHED) edit.putLong("$key$ENDED", recordedAt) else edit.remove("$key$ENDED")
            if (!same || starting) edit.putLong("$key$AT", recordedAt)
            var outstanding = if (changed) 0L else finishes(key)
            // Only the count read BEFORE this session can acknowledge a previous attempt.
            // Jellyfin will count this start even if the viewer stops short of the end.
            if (starting && outstanding > 0) {
                val attempted = store.getLong("$key$TARGET", -1)
                if (attempted in 1..requireNotNull(sessionPlayCount).toLong()) outstanding--
                edit.remove("$key$TARGET")
            }
            edit.putLong("$key$FINISHES", outstanding + if (!same && position == WATCHED) 1 else 0)
            if (changed) edit.remove("$key$SEEN").remove("$key$ECHO").remove("$key$TARGET")
            if (changed || completionMs != null) edit.remove("$key$RECOVERED")
            // A lost session reply may already have counted this finish on the server.
            if (sessionPlayCount != null && position == WATCHED) {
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
                        .remove("$key$ENDED")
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

    /** Keep the durable checkpoint, but don't poll an unavailable item until this viewer is picked again. */
    fun defer(titleId: String) {
        synchronized(LOCK) { deferred["$prefix$titleId"] = SystemClock.elapsedRealtime() }
    }

    /** Oldest viewing first. A live session reports its own progress. */
    fun unsent(): List<String> {
        val all = store.all
        return all.keys
            .filter { it.startsWith(prefix) && it.endsWith(AT) }
            .map { it.removeSuffix(AT) }
            .filterNot { unavailable(it) }
            .sortedBy { (all["$it$LATEST"] ?: all["$it$AT"]) as? Long }
            .map { it.removePrefix(prefix) }
    }

    /**
     * Sends [titleId]'s unsent progress unless someone else reported viewing it later. Plex stamps each report,
     * so a stamp other than the one after this box's last send, and later than this box's progress, wins.
     * A queued pause expires if playback has written a newer checkpoint than [throughMs]. Draining the journal
     * leaves that null, and skips a title another drain had refused while this one waited. An older unsent finish
     * of another copy goes first, because this title's later stamp would hide it.
     * [read] and [send] may throw; then the progress stays for the next sync. Returns whether it sent, or
     * null when there is no pending change or a write is still awaiting confirmation.
     */
    fun sync(
        titleId: String,
        read: () -> RemoteProgress,
        throughMs: Long? = null,
        countOnStart: Boolean = false,
        send: (Unsent) -> Unit,
    ): Boolean? =
        synchronized(syncLock) {
            val key = "$prefix$titleId"
            val checkpoint =
                synchronized(LOCK) {
                    if (key in reporting || (throughMs == null && key in deferred)) return null
                    pending(key)
                } ?: return null
            val (since, at, saved, guid) = checkpoint
            if (throughMs != null && at > throughMs) return null
            var remote = read()
            // A legacy checkpoint has no GUID. Keep it locally rather than guessing a new owner.
            if (guid != remote.guid) {
                defer(titleId)
                return null
            }
            val older = synchronized(LOCK) { unsentCopies(titleId, remote).filterValues { it < at }.keys }
            // An older place needn't go first. Plex ignores one in the first minute, so it might never arrive.
            if (older.any { finishes(it) > 0 }) return null
            // One that landed without its reply is still this box's.
            val landed = remote.offsetMs > 0 && older.any { store.getLong("$it$POSITION", 0) == remote.offsetMs }
            var newer = !landed && newer(key, remote, at)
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
                            .putLong("$key$ENDED", at)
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
                        val count = remote.playCount + 1L
                        // A higher count was meant for after another copy's finish, which hasn't been sent.
                        if (attempted in 0..count) {
                            attempted
                        } else {
                            if (newer) break
                            val edit = store.edit().putLong("$key$TARGET", count)
                            // Another copy's refused finish still expects this count. Leave it the next one.
                            for (copy in unsentCopies(titleId, remote).keys) {
                                val expected = store.getLong("$copy$TARGET", -1)
                                if (expected >= count) edit.putLong("$copy$TARGET", expected + 1)
                            }
                            if (!edit.commit()) return null
                            count
                        }
                    }
                // Jellyfin can count a session at start, before it receives the finish.
                if (remote.playCount < target || (countOnStart && !remote.watched)) {
                    if (newer) break
                    if (!jellyfin) {
                        synchronized(
                            LOCK,
                        ) { sendingFinish[key] = System.currentTimeMillis() / 1_000 * 1_000 }
                    }
                    try {
                        send(Unsent.Watched(at, maxOf(target, remote.playCount.toLong())))
                    } finally {
                        if (!jellyfin) {
                            synchronized(LOCK) {
                                // A Plex stamp after this request ended cannot be its missing reply.
                                if (!store.edit().putLong("$key$ATTEMPT", System.currentTimeMillis()).commit()) {
                                    Log.w("Bookmarks", "Could not persist finish attempt")
                                }
                                sendingFinish.remove(key)
                            }
                        }
                    }
                    remote = read()
                    if (remote.guid != guid || remote.playCount < target ||
                        (countOnStart && !remote.watched)
                    ) {
                        return null
                    }
                } else if (newer && conflictsWithFinish(key, remote, target)) {
                    break
                }
                synchronized(LOCK) {
                    if (pending(key)?.guid != guid) return null
                    val edit = store.edit().remove("$key$TARGET").putLong("$key$FINISHES", finishes(key) - 1)
                    remote.lastViewedAtMs?.let {
                        edit.recordStamp(key, at, unsentCopies(titleId, remote), it, setOf("0"))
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
                val copies = unsentCopies(titleId, after)
                // An earlier write can have landed without its reply. Its exact place is still this box's.
                if ((!newer || after.offsetMs == position) && stamp != null) {
                    val previous =
                        if (stamp ==
                            store.getLong("$key$SEEN", -1)
                        ) {
                            store.getStringSet("$key$ECHO", null).orEmpty()
                        } else {
                            emptySet()
                        }
                    val echoes = previous + position.coerceAtLeast(0).toString() + after.offsetMs.toString()
                    edit.recordStamp(key, at, copies, stamp, echoes)
                }
                // Another copy watched before this one's latest moment still goes first, then this place again.
                val overtaken = copies.values.any { it > at && it < local.at }
                val current =
                    local.since == since && samePlace(local.position, position) && (!newer || local.at == at) &&
                        !overtaken
                // Plex acknowledges the timeline request but stores no bookmark through 60 s.
                val confirmed =
                    newer || position == WATCHED || after.offsetMs == position || (!jellyfin && position <= 60_000)
                if (current && confirmed) {
                    val settled =
                        when {
                            !newer -> local.position
                            after.watched && after.offsetMs == 0L -> WATCHED
                            else -> after.offsetMs
                        }
                    if (newer) {
                        edit.putLong("$key$POSITION", settled).remove("$key$TARGET").remove("$key$FINISHES")
                    }
                    // A sibling may already have sent its older pause. Downloads still reads its
                    // local position, so update both the place and the cutoff for late checkpoints.
                    for ((id, owner) in after.copies - titleId) {
                        val copy = "$prefix$id"
                        val last = store.getLong("$copy$LATEST", store.getLong("$copy$AT", -1))
                        if (last !in 0L until at || store.getString("$copy$GUID", null) != owner ||
                            finishes(copy) > 0
                        ) {
                            continue
                        }
                        edit.putLong("$copy$POSITION", settled).putLong("$copy$LATEST", local.at)
                        edit.remove("$copy$AT")
                    }
                    edit.remove("$key$AT")
                }
                if (!edit.commit()) Log.w("Bookmarks", "Could not persist progress acknowledgement")
                if (!confirmed) return null
            }
            !newer
        }

    companion object {
        /** When the server refused each title, on the clock that counts from boot. */
        private val deferred = mutableMapOf<String, Long>()

        private fun unavailable(key: String) = synchronized(LOCK) { key in reporting || key in deferred }

        /**
         * Gives what [serverId] refused another chance, unless it was refused after [since], when this viewer was
         * picked or the app opened. That attempt was already this one's.
         */
        fun reconnect(
            serverId: String,
            since: Long = SystemClock.elapsedRealtime(),
        ) {
            val viewer = "${serverId.length}:$serverId"
            synchronized(LOCK) { deferred.entries.removeAll { (key, at) -> key.startsWith(viewer) && at <= since } }
        }

        /** Read the same length-prefixed viewer keys used by the journal, even after file deletion. */
        fun pendingServers(context: Context): Set<String> =
            context
                .getSharedPreferences(
                    "playback-progress",
                    Context.MODE_PRIVATE,
                ).all.keys
                .mapNotNullTo(mutableSetOf()) { key ->
                    if (!key.endsWith(AT)) return@mapNotNullTo null
                    if (unavailable(key.removeSuffix(AT))) return@mapNotNullTo null
                    val length = key.substringBefore(':').toIntOrNull() ?: return@mapNotNullTo null
                    val rest = key.substringAfter(':').removeSuffix(AT)
                    if (length in 1 until rest.length) rest.take(length) else null
                }

        /** One journal file, written by the player and by whoever drains it on connect. */
        private val LOCK = Any()
        private val reporting = mutableMapOf<String, PlaybackProgress>()
        private val sendingFinish = mutableMapOf<String, Long>()
        private val syncLocks = ConcurrentHashMap<String, Any>()
        private const val LATEST = ":latest"
        private const val ENDED = ":ended"
        private const val RECOVERED = ":recoveredCompletion"
        private const val FINISHES = ":finishes"
        private const val TARGET = ":target"
        private const val ATTEMPT = ":attempt"
        private const val POSITION = ":position"
        private const val AT = ":at"
        private const val MANUAL = ":manual"
        private const val SEEN = ":seen"
        private const val GUID = ":guid"
        private const val ECHO = ":echo"
        private const val WATCHED = -1L
    }
}
