package com.sammykins.player.feature.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinRecording
import com.sammykins.player.jellyfin.Tuners
import com.sammykins.player.jellyfin.deleteRecording
import com.sammykins.player.jellyfin.liveChannels
import com.sammykins.player.jellyfin.programmes
import com.sammykins.player.jellyfin.tune
import com.sammykins.player.model.Booking
import com.sammykins.player.model.GuideDay
import com.sammykins.player.model.LiveChannel
import com.sammykins.player.model.Programme
import com.sammykins.player.model.RecordingRule
import com.sammykins.player.plex.PlexSource
import com.sammykins.player.plex.PlexTunerBusy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal class Station(
    val channel: LiveChannel<*>,
    val listings: (GuideDay) -> List<Programme<*>>,
    /** Names the server when the guide covers several. */
    val server: String? = null,
    val dvr: Dvr? = null,
    val tune: () -> Broadcast,
) {
    val label = listOf(channel.number, channel.name).filter { it.isNotBlank() }.distinct().joinToString(" ")
}

internal sealed interface TvPage {
    data object Loading : TvPage

    data object Unavailable : TvPage

    /** The server answered, and offers this viewer no channels. */
    data object Empty : TvPage

    data class Guide(
        val stations: List<Station>,
    ) : TvPage

    data class Watch(
        val station: Station,
    ) : TvPage

    /** [items] is null when finished recordings are in the library instead. */
    data class Saved(
        val items: List<JellyfinRecording>?,
    ) : TvPage
}

internal sealed interface Question {
    data class Options(
        val station: Station,
        val show: Programme<*>,
        val series: Boolean,
    ) : Question

    data class Overlap(
        val options: Options,
        val rule: RecordingRule,
        val clashes: List<Booking>,
    ) : Question

    data class Cancel(
        val timer: Booking,
    ) : Question

    data class Delete(
        val item: JellyfinRecording,
    ) : Question

    data object Busy : Question

    /** Every tuner is taken, by a recording this viewer may not be able to see. */
    data class NoTuner(
        val show: Programme<*>,
    ) : Question

    data object Failed : Question
}

internal fun List<Booking>.booking(show: Programme<*>): Booking? = firstOrNull { it.covers(show) }

/** Whether [show] will be recorded. The server may have refused its booking. */
internal fun List<Booking>.records(show: Programme<*>) = booking(show)?.refused == false

private fun PlexSource.stations(): List<Station> {
    val tv = server.liveTv
    val dvr = PlexDvr(this, name)
    return tv.channels().map { channel ->
        Station(channel, { tv.programmes(channel.id, it) }, name, dvr) { Broadcast(tv.tune(channel.id)) }
    }
}

/** Opens on the guide, or straight on the [start] channel. */
internal class LiveTvModel private constructor(
    private val jellyfin: Jellyfin?,
    private var start: LiveChannel<*>?,
    private val stations: () -> List<Station>,
) : ViewModel() {
    constructor(sources: List<PlexSource>, start: LiveChannel<*>? = null) : this(null, start, {
        // One server failing doesn't hide the others' channels.
        val lineups = sources.map { runCatching(it::stations) }
        if (lineups.isNotEmpty() && lineups.all { it.isFailure }) lineups.first().getOrThrow()
        lineups.flatMap { it.getOrDefault(emptyList()) }
    })

    constructor(server: Jellyfin, tuners: Tuners, start: LiveChannel<*>? = null) : this(server, start, {
        val dvr = JellyfinDvr(server)
        server.liveChannels().map { channel ->
            Station(channel, { server.programmes(channel.id, it) }, dvr = dvr) {
                Broadcast(server.tune(channel.id, tuners))
            }
        }
    })

    var page by mutableStateOf<TvPage>(TvPage.Loading)
        private set
    var question by mutableStateOf<Question?>(null)
        private set

    /** Only the servers this viewer can record on, once they have answered. */
    var bookings by mutableStateOf<Map<Dvr, List<Booking>>>(emptyMap())
        private set
    val place = GuidePlace(Instant.now())
    val tuner = Mutex()

    /** Whether a channel from Home is about to play, so the guide shouldn't show first. */
    val opening get() = start != null
    private var guide = TvPage.Guide(emptyList())
    private var request: Job? = null
    private val readers = Semaphore(4)
    private val listings = mutableStateMapOf<Pair<Station, LocalDate>, List<Programme<*>>>()

    /** Rows being read, and whether any has answered. When none does, the server is out of reach. */
    private var reading = 0
    private var answered = false

    init {
        refresh()
    }

    fun refresh() {
        request?.cancel()
        page = TvPage.Loading
        bookings = emptyMap()
        listings.clear()
        answered = false
        request =
            viewModelScope.launch {
                val channels = withContext(Dispatchers.IO) { runCatching(stations).getOrNull() }
                if (channels.isNullOrEmpty()) {
                    page = if (channels == null) TvPage.Unavailable else TvPage.Empty
                    return@launch
                }
                guide = TvPage.Guide(channels)
                // A channel the server has since dropped opens the guide instead.
                val first = channels.indexOfFirst { it.channel.id == start?.id }
                if (first < 0) start = null
                val row = if (first < 0) place.station.coerceIn(channels.indices) else first
                if (row != place.station) place.across(row, emptyList(), Instant.now())
                page = if (first < 0) guide else TvPage.Watch(channels[first])
                keep(withContext(Dispatchers.IO) { dvrs.read() })
                // A programme chosen before now couldn't offer its series.
                val asked = question as? Question.Options
                val dvr = asked?.station?.dvr
                if (asked != null && dvr in bookings) {
                    val series =
                        withContext(Dispatchers.IO) {
                            runCatching { dvr?.canRecordSeries(asked.show) == true }.getOrDefault(false)
                        }
                    if (question === asked) question = asked.copy(series = series)
                }
            }
    }

    fun listings(
        station: Station,
        date: LocalDate,
    ) = listings[station to date]

    suspend fun load(
        station: Station,
        date: LocalDate,
    ) {
        val key = station to date
        if (key in listings) return
        val day = GuideDay(date, ZoneId.systemDefault())
        reading++
        val shows =
            try {
                readers.withPermit {
                    withContext(Dispatchers.IO) { runCatching { station.listings(day) }.getOrNull() }
                }
            } finally {
                reading--
            }
        if (shows != null) answered = true
        // The other rows still work, and this channel can still be tried.
        listings[key] = shows.orEmpty()
        if (!answered && reading == 0 && station.server == null && page is TvPage.Guide) page = TvPage.Unavailable
    }

    fun select(
        station: Station,
        show: Programme<*>?,
    ) {
        val now = Instant.now()
        if (show != null && show.end <= now) return
        place.stand(guide.stations.indexOf(station), Block(show, show?.start ?: now, show?.end ?: now), now)
        if (show == null || show.airing(now)) {
            page = TvPage.Watch(station)
        } else {
            options(station, show)
        }
    }

    /** What the viewer can record from [station] is booked for, or null when they can't record from it. */
    fun timers(station: Station): List<Booking>? = bookings[station.dvr]

    private val dvrs get() = guide.stations.mapNotNull { it.dvr }.distinct()

    private fun List<Dvr>.read() = associateWith { runCatching { it.bookings() } }

    /** A server that didn't answer keeps what it last said. One that refuses this viewer loses its bookings. */
    private fun keep(answers: Map<Dvr, Result<List<Booking>?>>) {
        bookings =
            buildMap {
                putAll(bookings)
                answers.forEach { (dvr, answer) ->
                    answer.onSuccess { if (it == null) remove(dvr) else put(dvr, it) }
                }
            }
    }

    fun options(
        station: Station,
        show: Programme<*>,
    ) {
        val dvr = station.dvr
        if (dvr == null || dvr !in bookings) {
            question = Question.Options(station, show, false)
        } else {
            recording(dvr) { Question.Options(station, show, dvr.canRecordSeries(show)) }
        }
    }

    fun confirm(prompt: Question) {
        question = prompt
    }

    fun record(
        options: Question.Options,
        rule: RecordingRule,
        replace: Booking? = null,
    ) {
        val dvr = options.station.dvr ?: return
        recording(dvr) {
            try {
                val conflicts = dvr.record(options.show, rule, replace)
                if (conflicts.isEmpty()) null else Question.Overlap(options, rule, conflicts)
            } catch (_: PlexTunerBusy) {
                Question.NoTuner(options.show)
            }
        }
    }

    fun cancel(timer: Booking) {
        val dvr = bookings.entries.firstOrNull { timer in it.value }?.key ?: return
        recording(dvr) {
            dvr.cancel(timer)
            null
        }
    }

    fun delete(item: JellyfinRecording) =
        recording {
            jellyfin?.deleteRecording(item)
            null
        }

    fun saved() = recording(openSaved = true) { null }

    /** Runs [action] on [dvr], then reads its bookings again. Without one, reads every server's. */
    private fun recording(
        dvr: Dvr? = null,
        openSaved: Boolean = page is TvPage.Saved,
        action: () -> Question?,
    ) {
        if (question == Question.Busy) return
        question = Question.Busy
        request =
            viewModelScope.launch {
                try {
                    val result = withContext(Dispatchers.IO) { action() }
                    val answers = withContext(Dispatchers.IO) { (if (dvr == null) dvrs else listOf(dvr)).read() }
                    if (answers.values.all { it.isFailure }) answers.values.firstOrNull()?.getOrThrow()
                    keep(answers)
                    if (openSaved) {
                        page = TvPage.Saved(withContext(Dispatchers.IO) { bookings.keys.firstOrNull()?.recordings() })
                    }
                    question = result
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    question = Question.Failed
                }
            }
    }

    /** Leaves the player for the guide, even when Back would leave Live TV. */
    fun changeChannel() {
        start = null
        page = guide
    }

    fun back(exit: () -> Unit) {
        when (val prompt = question) {
            Question.Busy -> Unit
            is Question.Overlap -> question = prompt.options
            null -> if (page is TvPage.Saved || (page is TvPage.Watch && start == null)) page = guide else exit()
            else -> question = null
        }
    }
}
