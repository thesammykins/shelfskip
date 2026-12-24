package com.sammykins.player.feature.livetv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.FilterChip
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.MediaProgress
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.catalogInsets
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinRecording
import com.sammykins.player.jellyfin.JellyfinTimer
import com.sammykins.player.jellyfin.RecordingRule
import com.sammykins.player.jellyfin.Tuners
import com.sammykins.player.jellyfin.canDeleteRecording
import com.sammykins.player.model.Programme
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun LiveTvRoute(
    server: PlexServer,
    output: PlaybackOutput,
    onVideo: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val model = viewModel(key = server.storageId) { LiveTvModel(server) }
    LiveTv(model, output, onVideo, onBack, null, {})
}

@Composable
fun LiveTvRoute(
    server: Jellyfin,
    tuners: Tuners,
    output: PlaybackOutput,
    onVideo: (Boolean) -> Unit,
    onBack: () -> Unit,
    onRecording: (String) -> Unit,
) {
    val model = viewModel(key = server.storageId) { LiveTvModel(server, tuners) }
    LiveTv(model, output, onVideo, onBack, server, onRecording)
}

@Composable
private fun LiveTv(
    model: LiveTvModel,
    output: PlaybackOutput,
    onVideo: (Boolean) -> Unit,
    onBack: () -> Unit,
    server: Jellyfin?,
    onRecording: (String) -> Unit,
) {
    val page = model.page
    val prompt = model.question
    val timers = model.timers
    val back = { model.back(onBack) }
    var asked by remember { mutableStateOf<Any?>(null) }
    BackHandler(enabled = prompt != null || page is TvPage.Watch || page is TvPage.Saved, onBack = back)
    val now by produceState(Instant.now()) {
        while (true) {
            value = Instant.now()
            delay(1000)
        }
    }
    val today = now.atZone(ZoneId.systemDefault()).toLocalDate()
    if (page is TvPage.Watch) {
        val station = page.station
        DisposableEffect(onVideo) {
            onVideo(true)
            onDispose { onVideo(false) }
        }
        LaunchedEffect(station, today) { model.load(station, today) }
        val show = model.listings(station, today)?.firstOrNull { it.airing(now) }
        val record =
            if (show != null && timers != null) {
                ButtonAction(
                    if (timers.booking(show) != null) "Scheduled" else "Record",
                    { model.options(station, show) },
                )
            } else {
                null
            }
        LivePlayer(station, model.tuner, output, show?.title, record, prompt != null, back)
    }
    if (prompt != null) {
        RecordingQuestion(
            prompt,
            timers,
            back,
            model::confirm,
            model::record,
            model::cancel,
            model::delete,
            model::saved,
        )
        return
    }
    when (page) {
        TvPage.Loading -> {
            WaitForTv()
        }

        TvPage.Unavailable -> {
            TvMessage("Server unavailable", "Live TV", back, listOf(ButtonAction("Try again", model::refresh)))
        }

        is TvPage.Guide -> {
            val date = if (model.tomorrow) today.plusDays(1) else today
            TvGuide(
                page.stations,
                now,
                model.tomorrow,
                timers,
                model.restoreStation,
                model.restoreShow,
                { station ->
                    LaunchedEffect(station, date) { model.load(station, date) }
                    model.listings(station, date)
                },
                model::day,
                model::select,
                model::saved,
                back,
            )
        }

        is TvPage.Saved -> {
            SavedRecordings(
                timers.orEmpty(),
                page.items,
                { item ->
                    withContext(
                        Dispatchers.IO,
                    ) { runCatching { server?.canDeleteRecording(item) == true }.getOrDefault(false) }
                },
                { question ->
                    asked =
                        when (question) {
                            is Question.Cancel -> question.timer.row
                            is Question.Delete -> question.item.id
                            else -> null
                        }
                    model.confirm(question)
                },
                onRecording,
                back,
                asked,
            )
        }

        is TvPage.Watch -> {
            return
        }
    }
}

internal fun Instant.clock(): String =
    DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(atZone(ZoneId.systemDefault()))

private fun Instant.dateTime(): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).format(atZone(ZoneId.systemDefault()))

@Composable
private fun Back(
    back: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PlayerButton(ButtonAction("Back", back, PlayerIcons.Back, iconOnly = true), modifier)
}

@Composable
internal fun WaitForTv() =
    PlayerBackground {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Loading() }
    }

@Composable
internal fun TvGuide(
    stations: List<Station>,
    now: Instant,
    tomorrow: Boolean,
    timers: List<JellyfinTimer>?,
    restoreStation: Int,
    restoreShow: String?,
    listings: @Composable (Station) -> List<Programme<*>>?,
    day: (Boolean) -> Unit,
    select: (Station, Programme<*>?) -> Unit,
    saved: () -> Unit,
    back: () -> Unit,
) = PlayerBackground {
    Column(Modifier.fillMaxSize().catalogInsets(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Back(back)
            PlayerText("Live TV", Modifier.weight(1f), style = PlayerTheme.type.headline, maxLines = 1)
            if (timers != null) PlayerButton(ButtonAction("Recordings", saved))
        }
        val nextDay = remember { FocusRequester() }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip("Today", !tomorrow, { day(false) })
            FilterChip("Tomorrow", tomorrow, { day(true) }, Modifier.focusRequester(nextDay))
        }
        key(tomorrow) {
            val scroll = rememberLazyListState(restoreStation)
            var restored by remember { mutableStateOf(false) }
            LazyColumn(state = scroll, contentPadding = PaddingValues(vertical = 4.dp)) {
                itemsIndexed(stations) { index, station ->
                    val channel = station.channel
                    val shows = listings(station)?.filter { it.end > now }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.fillParentMaxWidth(.21f).padding(end = 6.dp)) {
                            if (channel.number.isNotBlank()) {
                                PlayerText(
                                    channel.number,
                                    style = PlayerTheme.type.title,
                                    color = PlayerTheme.colors.primary,
                                    maxLines = 1,
                                )
                            }
                            if (channel.name != channel.number) {
                                PlayerText(channel.name, style = PlayerTheme.type.label, maxLines = 2)
                            }
                        }
                        if (shows == null) {
                            Loading(Modifier.padding(18.dp))
                        } else if (tomorrow && shows.isEmpty()) {
                            PlayerText("No listings", Modifier.padding(16.dp))
                            if (!restored && index == restoreStation) {
                                LaunchedEffect(Unit) { restored = nextDay.requestFocus() }
                            }
                        } else {
                            val cells =
                                buildList {
                                    if (!tomorrow && shows.none { it.airing(now) }) add(null)
                                    addAll(shows)
                                }
                            val target =
                                if (index == restoreStation) {
                                    cells.indexOfFirst { it?.id == restoreShow }.coerceAtLeast(0)
                                } else {
                                    0
                                }
                            BoxWithConstraints {
                                val width = ((maxWidth - 20.dp) / 2).coerceAtLeast(118.dp)
                                val row = rememberLazyListState(target)
                                LazyRow(
                                    state = row,
                                    modifier = Modifier.focusRestorer(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    contentPadding = PaddingValues(6.dp),
                                ) {
                                    itemsIndexed(cells, key = { _, show -> show?.id ?: "" }) { col, show ->
                                        val focus = remember { FocusRequester() }
                                        val scheduled = show != null && timers.orEmpty().booking(show) != null
                                        ProgrammeCell(
                                            station,
                                            show,
                                            now,
                                            scheduled,
                                            Modifier.width(width).focusRequester(focus),
                                        ) { select(station, show) }
                                        if (!restored && index == restoreStation && col == target) {
                                            LaunchedEffect(Unit) { restored = focus.requestFocus() }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgrammeCell(
    station: Station,
    show: Programme<*>?,
    now: Instant,
    scheduled: Boolean,
    modifier: Modifier = Modifier,
    select: () -> Unit,
) {
    val live = show == null || show.airing(now)
    val at = if (live) "Now" else checkNotNull(show).start.clock()
    val title = show?.title ?: "Watch live"
    WideRow(
        select,
        modifier.semantics {
            contentDescription = "${station.label}, $at, $title" + if (scheduled) ", scheduled" else ""
        },
        verticalPadding = 9.dp,
    ) {
        Column(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            PlayerText(if (scheduled) "● $at" else at, style = PlayerTheme.type.label, maxLines = 1)
            PlayerText(title, maxLines = 2)
            if (live && show != null) {
                val elapsed = now.epochSecond - show.start.epochSecond
                MediaProgress(elapsed.toFloat() / (show.end.epochSecond - show.start.epochSecond).coerceAtLeast(1))
            }
        }
    }
}

/** A series rule carries the ID of the episode it was made from, which can have a timer of its own. */
private val JellyfinTimer.row get() = "$rule ${programme.id}"

@Composable
internal fun SavedRecordings(
    timers: List<JellyfinTimer>,
    items: List<JellyfinRecording>,
    canDelete: suspend (JellyfinRecording) -> Boolean,
    confirm: (Question) -> Unit,
    play: (String) -> Unit,
    back: () -> Unit,
    /** The row whose question just closed. It takes focus again if it's still listed. */
    asked: Any? = null,
) = PlayerBackground {
    val focus = remember { FocusRequester() }
    val rows = timers.map { it.row } + items.map { it.id }
    val target = rows.indexOf(asked)
    val checkDelete by rememberUpdatedState(canDelete)
    Column(Modifier.fillMaxSize().catalogInsets(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Back(back, if (target < 0) Modifier.focusRequester(focus) else Modifier)
            PlayerText("Recordings", style = PlayerTheme.type.headline)
        }
        // Each heading is a row, and so is the message under an empty one.
        val heading = if (target < timers.size) 1 else 2 + if (timers.isEmpty()) 1 else 0
        val list = rememberLazyListState(if (target < 0) 0 else target + heading)

        fun row(id: String) = if (id == rows.getOrNull(target)) Modifier.focusRequester(focus) else Modifier
        LaunchedEffect(Unit) {
            withFrameNanos {}
            focus.requestFocus()
        }
        LazyColumn(
            state = list,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(8.dp),
        ) {
            item { PlayerText("Scheduled", style = PlayerTheme.type.title) }
            if (timers.isEmpty()) item { PlayerText("Nothing scheduled") }
            items(timers) { timer ->
                val show = timer.programme
                WideRow({ confirm(Question.Cancel(timer)) }, row(timer.row).fillMaxWidth()) {
                    Column {
                        PlayerText(show.title + if (timer.rule == RecordingRule.Series) " · Series" else "")
                        PlayerText(show.start.dateTime(), style = PlayerTheme.type.label)
                    }
                }
            }
            item { PlayerText("Recorded", style = PlayerTheme.type.title) }
            if (items.isEmpty()) item { PlayerText("No recordings") }
            items(items, key = { it.id }) { item ->
                val allowed by produceState(false, item) { value = checkDelete(item) }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    WideRow({ play(item.id) }, row(item.id).weight(1f)) { PlayerText(item.title) }
                    if (allowed) PlayerButton(ButtonAction("Delete", { confirm(Question.Delete(item)) }))
                }
            }
        }
    }
}

@Composable
internal fun TvMessage(
    title: String,
    caption: String,
    back: () -> Unit,
    actions: List<ButtonAction>,
) = PlayerBackground {
    val focus = remember { FocusRequester() }
    Column(
        Modifier.fillMaxSize().catalogInsets().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Back(back, if (actions.isEmpty()) Modifier.focusRequester(focus) else Modifier)
        PlayerText(caption, color = PlayerTheme.colors.onSurfaceVariant)
        PlayerText(title, style = PlayerTheme.type.headline)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            actions.forEachIndexed { i, action ->
                PlayerButton(
                    action,
                    if (i ==
                        0
                    ) {
                        Modifier.focusRequester(focus)
                    } else {
                        Modifier
                    },
                )
            }
        }
    }
    LaunchedEffect(title) { focus.requestFocus() }
}

@Composable
private fun RecordingQuestion(
    prompt: Question,
    timers: List<JellyfinTimer>?,
    back: () -> Unit,
    confirm: (Question) -> Unit,
    record: (Question.Options, RecordingRule, JellyfinTimer?) -> Unit,
    cancel: (JellyfinTimer) -> Unit,
    delete: (JellyfinRecording) -> Unit,
    saved: () -> Unit,
) {
    val keep = ButtonAction("Keep", back, primary = true)
    when (prompt) {
        Question.Busy -> {
            WaitForTv()
        }

        Question.Failed -> {
            TvMessage(
                "Couldn’t confirm the recording",
                "Live TV",
                back,
                listOf(ButtonAction("Check recordings", saved)),
            )
        }

        is Question.Options -> {
            val show = prompt.show
            val timer = timers?.booking(show)
            val actions =
                buildList {
                    if (timer != null) {
                        add(ButtonAction("Cancel recording", { confirm(Question.Cancel(timer)) }))
                    } else if (timers != null) {
                        add(ButtonAction("Record", { record(prompt, RecordingRule.Once, null) }, primary = true))
                        if (prompt.series) {
                            add(
                                ButtonAction("Record series", { record(prompt, RecordingRule.Series, null) }),
                            )
                        }
                    }
                }
            TvMessage(
                show.title,
                "${prompt.station.label} · ${show.start.dateTime()} to ${show.end.clock()}",
                back,
                actions,
            )
        }

        is Question.Overlap -> {
            val show = prompt.options.show
            val other = prompt.clashes.singleOrNull()
            val title = if (other == null) "Several recordings overlap" else "Which recording should stay?"
            val caption = "${show.title} overlaps ${prompt.clashes.joinToString { it.programme.title }}."
            val actions =
                if (other == null) {
                    listOf(keep, ButtonAction("Recordings", saved))
                } else {
                    listOf(
                        ButtonAction("Keep ${other.programme.title}", back, primary = true),
                        ButtonAction("Record ${show.title} instead", { record(prompt.options, prompt.rule, other) }),
                    )
                }
            TvMessage(title, caption, back, actions)
        }

        is Question.Cancel -> {
            val series = prompt.timer.rule == RecordingRule.Series
            val title = if (series) "Cancel the series?" else "Cancel the recording?"
            TvMessage(
                title,
                prompt.timer.programme.title,
                back,
                listOf(
                    keep,
                    ButtonAction("Cancel recording", {
                        cancel(prompt.timer)
                    }),
                ),
            )
        }

        is Question.Delete -> {
            TvMessage(
                "Delete ${prompt.item.title} from the server?",
                "Recordings",
                back,
                listOf(keep, ButtonAction("Delete", { delete(prompt.item) })),
            )
        }
    }
}
