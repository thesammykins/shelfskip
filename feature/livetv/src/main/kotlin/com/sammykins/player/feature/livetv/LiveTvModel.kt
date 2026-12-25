package com.sammykins.player.feature.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinChannelId
import com.sammykins.player.jellyfin.JellyfinRecording
import com.sammykins.player.jellyfin.JellyfinTimer
import com.sammykins.player.jellyfin.RecordingRule
import com.sammykins.player.jellyfin.Tuners
import com.sammykins.player.jellyfin.canManageRecordings
import com.sammykins.player.jellyfin.canRecordSeries
import com.sammykins.player.jellyfin.cancel
import com.sammykins.player.jellyfin.deleteRecording
import com.sammykins.player.jellyfin.liveChannels
import com.sammykins.player.jellyfin.programmes
import com.sammykins.player.jellyfin.record
import com.sammykins.player.jellyfin.recordings
import com.sammykins.player.jellyfin.timers
import com.sammykins.player.jellyfin.tune
import com.sammykins.player.model.GuideDay
import com.sammykins.player.model.LiveChannel
import com.sammykins.player.model.Programme
import com.sammykins.player.plex.PlexSource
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

    data class Saved(
        val items: List<JellyfinRecording>,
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
        val clashes: List<JellyfinTimer>,
    ) : Question

    data class Cancel(
        val timer: JellyfinTimer,
    ) : Question

    data class Delete(
        val item: JellyfinRecording,
    ) : Question

    data object Busy : Question

    data object Failed : Question
}

/** A series rule keeps the programme it was made from, even after that episode is cancelled. */
internal fun List<JellyfinTimer>.booking(show: Programme<*>): JellyfinTimer? =
    firstOrNull { it.rule == RecordingRule.Once && it.programme == show }

private fun PlexSource.stations(): List<Station> {
    val tv = server.liveTv
    return tv.channels().map { channel ->
        Station(channel, { tv.programmes(channel.id, it) }, name) { Broadcast(tv.tune(channel.id)) }
    }
}

/** Opens on the guide, or straight on the [start] channel. */
internal class LiveTvModel private constructor(
    private val dvr: Jellyfin?,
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
        server.liveChannels().map { channel ->
            Station(channel, { server.programmes(channel.id, it) }) { Broadcast(server.tune(channel.id, tuners)) }
        }
    })

    var page by mutableStateOf<TvPage>(TvPage.Loading)
        private set
    var question by mutableStateOf<Question?>(null)
        private set
    var timers by mutableStateOf<List<JellyfinTimer>?>(null)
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
        timers = null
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
                if (dvr != null) {
                    timers =
                        withContext(Dispatchers.IO) {
                            runCatching { if (dvr.canManageRecordings()) dvr.bookings() else null }.getOrNull()
                        }
                    // A programme chosen before now couldn't offer its series.
                    val asked = question as? Question.Options
                    if (asked != null && timers != null) {
                        val series =
                            withContext(Dispatchers.IO) {
                                runCatching { dvr.canRecordSeries(asked.show.recordable()) }.getOrDefault(false)
                            }
                        if (question === asked) question = asked.copy(series = series)
                    }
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

    private fun Jellyfin.bookings() = timers(RecordingRule.Series) + timers(RecordingRule.Once)

    // The station came from this viewer's Jellyfin lineup. The client rechecks it before every write.
    private fun Programme<*>.recordable() = Programme(channel as JellyfinChannelId, id, title, start, end)

    fun options(
        station: Station,
        show: Programme<*>,
    ) {
        if (timers == null) {
            question = Question.Options(station, show, false)
        } else {
            recording { Question.Options(station, show, canRecordSeries(show.recordable())) }
        }
    }

    fun confirm(prompt: Question) {
        question = prompt
    }

    fun record(
        options: Question.Options,
        rule: RecordingRule,
        replace: JellyfinTimer? = null,
    ) {
        recording {
            val conflicts = record(options.show.recordable(), rule, replace)
            if (conflicts.isEmpty()) null else Question.Overlap(options, rule, conflicts)
        }
    }

    fun cancel(timer: JellyfinTimer) =
        recording {
            this.cancel(timer)
            null
        }

    fun delete(item: JellyfinRecording) =
        recording {
            deleteRecording(item)
            null
        }

    fun saved() = recording(openSaved = true) { null }

    private fun recording(
        openSaved: Boolean = page is TvPage.Saved,
        action: Jellyfin.() -> Question?,
    ) {
        if (dvr == null || question == Question.Busy) return
        question = Question.Busy
        request =
            viewModelScope.launch {
                try {
                    val result = withContext(Dispatchers.IO) { dvr.action() }
                    timers = withContext(Dispatchers.IO) { dvr.bookings() }
                    if (openSaved) page = TvPage.Saved(withContext(Dispatchers.IO) { dvr.recordings() })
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
