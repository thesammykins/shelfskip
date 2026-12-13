package com.sammykins.player.party

import kotlinx.serialization.Serializable
import java.security.SecureRandom

enum class PauseRequest { None, Pending, Declined }

/** Everything a guest tells the host: its readiness for one sequence and how many pauses it has asked for. */
@Serializable
internal data class Report(
    val sequence: Int,
    val ready: Boolean,
    val asks: Int,
    val n: Long,
    val sent: Long,
)

/** What the host tells one guest. [n] only increases, and [echo] returns the guest's [Report.sent] for the clock. */
@Serializable
internal data class Snapshot(
    val time: Long,
    val timeline: Timeline,
    val n: Long,
    val echo: Long? = null,
)

private val NAMES =
    listOf(
        "Wren",
        "Moss",
        "Fern",
        "Birch",
        "Heron",
        "Otter",
        "Juniper",
        "Robin",
        "Cedar",
        "Finch",
        "Willow",
        "Lark",
        "Maple",
        "Hazel",
        "Sparrow",
        "Rowan",
        "Aspen",
        "Clover",
        "Pebble",
        "Sage",
        "Linden",
        "Kestrel",
        "Tansy",
        "Alder",
    )

/**
 * The host's copy of the room, shared by both transports. A seat exists only after its first authenticated report,
 * so a stranger who reaches the relay can't hold playback. Guests never see another seat: each gets counts, its own
 * generated name and its own pause request. Callers hold the session lock.
 */
internal class HostRoom(
    private val clock: () -> Long,
) {
    private class Seat(
        val name: String?,
    ) {
        var online = true
        var ready = false
        var asks = 0
        var request = PauseRequest.None
        var last = 0L
    }

    private val names = NAMES.shuffled(SecureRandom())
    private val seats = linkedMapOf(0 to Seat(null))
    private var pausedFor: String? = null
    var state = Timeline(0, 0, null, 0, null, false, 0, 1)
        private set

    val guests get() = seats.keys.filter { it != 0 }

    private fun name(seat: Int): String {
        val taken = seats.values.mapNotNull { it.name }.toSet()
        return names.firstOrNull { it !in taken } ?: "Guest $seat"
    }

    fun online(
        seat: Int,
        online: Boolean,
    ) {
        val entry = seats[seat]?.takeIf { seat != 0 } ?: return
        entry.online = online
        if (!online) {
            entry.ready = false
            entry.request = PauseRequest.None
        }
        settle()
    }

    fun remove(seat: Int) {
        if (seat != 0 && seats.remove(seat) != null) settle()
    }

    /** Returns false for a replayed report. */
    fun report(
        seat: Int,
        report: Report,
    ): Boolean {
        if (seat == 0) return false
        val entry = seats.getOrPut(seat) { Seat(name(seat)) }
        if (report.n <= entry.last) return false
        entry.last = report.n
        entry.online = true
        if (report.sequence == state.sequence) entry.ready = report.ready
        if (report.asks > entry.asks) {
            entry.asks = report.asks
            if (state.requested) entry.request = PauseRequest.Pending
        }
        settle()
        return true
    }

    fun hostReady(
        sequence: Int,
        ready: Boolean,
    ) {
        if (sequence != state.sequence) return
        seats.getValue(0).ready = ready
        settle()
    }

    fun load(
        sequence: Int,
        item: PartyItem,
        autoplay: Boolean,
        playAnyway: Boolean,
    ) {
        if (sequence != state.sequence) return
        pausedFor = null
        state =
            state.copy(
                sequence = sequence + 1,
                index = state.index + 1,
                item = item,
                position = 0,
                start = null,
                requested = autoplay,
                playAnyway = playAnyway,
            )
        unready()
        settle()
    }

    fun play(
        sequence: Int,
        anyway: Boolean,
    ) {
        if (sequence != state.sequence || state.item == null) return
        pausedFor = null
        state = state.copy(requested = true, playAnyway = state.playAnyway || anyway)
        settle()
    }

    fun pause(sequence: Int) {
        if (sequence != state.sequence) return
        state = state.copy(requested = false)
        settle()
    }

    fun seek(
        sequence: Int,
        ms: Long,
    ) {
        val item = state.item ?: return
        if (sequence != state.sequence || ms !in 0 until item.duration) return
        state = state.copy(sequence = sequence + 1, position = ms, start = null)
        unready()
        settle()
    }

    /** Accepting pauses everyone. Declining tells only the guest who asked. Only the host can resume. */
    fun answer(accept: Boolean) {
        val asking = seats.values.firstOrNull { it.request == PauseRequest.Pending } ?: return
        if (accept) {
            pausedFor = asking.name
            state = state.copy(requested = false)
        } else {
            asking.request = PauseRequest.Declined
        }
        settle()
    }

    private fun unready() {
        for (seat in seats.values) seat.ready = false
    }

    private fun settle() {
        if (!state.requested) for (seat in seats.values) seat.request = PauseRequest.None
        val playing =
            state.requested &&
                seats.entries.all { (id, seat) -> (id != 0 && state.playAnyway) || (seat.online && seat.ready) }
        val start = state.start
        var next = state
        if (playing) {
            next = next.copy(start = start ?: (clock() + 900))
        } else if (start != null) {
            val position = next.position + (clock() - start).coerceAtLeast(0)
            next = next.copy(position = position.coerceAtMost(next.item?.duration ?: 0), start = null)
        }
        state =
            next.copy(
                ready = seats.values.count { it.online && it.ready },
                seats = seats.size,
                present = seats.values.count { it.online },
                guests = seats.values.filter { it.online }.mapNotNull { it.name },
                asking = seats.values.firstOrNull { it.request == PauseRequest.Pending }?.name,
                pausedFor = pausedFor,
            )
    }

    /** The guest's view leaves out every other seat's name, readiness and request. */
    fun view(seat: Int): Timeline? {
        val entry = seats[seat]?.takeIf { seat != 0 } ?: return null
        return state.copy(
            guests = emptyList(),
            asking = null,
            pausedFor = null,
            you = entry.name,
            request = entry.request,
        )
    }
}

/** A guest's outgoing report and its estimate of the host's clock. */
internal class GuestLink {
    private var sequence = -1
    private var ready = false
    private var asks = 0
    private var sent = 0L
    private var seen = 0L
    private var best = Long.MAX_VALUE
    var offset: Long? = null
        private set

    /** Returns true when the report changed. */
    @Synchronized
    fun status(
        sequence: Int,
        ready: Boolean,
    ): Boolean {
        if (this.sequence == sequence && this.ready == ready) return false
        this.sequence = sequence
        this.ready = ready
        return true
    }

    @Synchronized
    fun ask() {
        asks++
    }

    @Synchronized
    fun report() = Report(sequence, ready, asks, ++sent, now())

    /** Returns null for a replayed snapshot. */
    @Synchronized
    fun receive(snapshot: Snapshot): Timeline? {
        if (snapshot.n <= seen) return null
        seen = snapshot.n
        snapshot.echo?.let { echo ->
            val received = now()
            val rtt = received - echo
            if (rtt in 0..best) {
                best = rtt
                offset = snapshot.time + rtt / 2 - received
            }
        }
        return snapshot.timeline
    }

    @Synchronized
    fun reset() {
        sequence = -1
        ready = false
        best = Long.MAX_VALUE
        offset = null
    }
}
