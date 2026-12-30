package com.sammykins.player.feature.livetv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CatalogFrame
import com.sammykins.player.core.designsystem.CatalogLoading
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.CatalogStatus
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.ServerFilter
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.catalogInsets
import com.sammykins.player.core.designsystem.showsBack
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinRecording
import com.sammykins.player.jellyfin.Tuners
import com.sammykins.player.jellyfin.canDeleteRecording
import com.sammykins.player.model.Booking
import com.sammykins.player.model.LiveChannel
import com.sammykins.player.model.RecordingRule
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.plex.PlexSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Where the guide sits in the app: the menu around it and the channels already on Home. */
@Immutable
class LiveTvFrame(
    val destinations: List<NavDestination>,
    val selected: Int,
    val onSelect: (Int) -> Unit,
    val servers: ServerFilter? = null,
    val onHome: (LiveChannel<*>) -> Boolean,
    val toggleHome: (LiveChannel<*>) -> Unit,
)

/** [start] is a channel chosen on Home. It plays at once, and Back leaves instead of opening the guide. */
@Composable
fun LiveTvRoute(
    sources: List<PlexSource>,
    start: LiveChannel<*>?,
    frame: LiveTvFrame,
    output: PlaybackOutput,
    onVideo: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    var watching by remember { mutableStateOf(false) }
    var opening by remember { mutableStateOf(start) }
    var shown by remember { mutableStateOf(sources) }
    // Another server coming or going rebuilds the guide, but never interrupts a channel.
    LaunchedEffect(sources, watching) { if (!watching) shown = sources }
    val connections = shown.joinToString(":") { "${it.server.storageId}:${System.identityHashCode(it.server)}" }
    val model = viewModel(key = connections) { LiveTvModel(shown, opening) }
    LiveTv(model, frame, output, {
        watching = it
        onVideo(it)
        if (!it) opening = null
    }, onBack, null, {})
}

@Composable
fun LiveTvRoute(
    server: Jellyfin,
    tuners: Tuners,
    start: LiveChannel<*>?,
    frame: LiveTvFrame,
    output: PlaybackOutput,
    onVideo: (Boolean) -> Unit,
    onBack: () -> Unit,
    onRecording: (String) -> Unit,
) {
    val model = viewModel(key = server.storageId) { LiveTvModel(server, tuners, start) }
    LiveTv(model, frame, output, onVideo, onBack, server, onRecording)
}

@Composable
private fun LiveTv(
    model: LiveTvModel,
    frame: LiveTvFrame,
    output: PlaybackOutput,
    onVideo: (Boolean) -> Unit,
    onBack: () -> Unit,
    server: Jellyfin?,
    onRecording: (String) -> Unit,
) {
    val page = model.page
    val prompt = model.question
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
        val report by rememberUpdatedState(onVideo)
        DisposableEffect(Unit) {
            report(true)
            onDispose { report(false) }
        }
        LaunchedEffect(station, today) { model.load(station, today) }
        val show = model.listings(station, today)?.firstOrNull { it.airing(now) }
        val timers = model.timers(station)
        val record =
            if (show != null && timers != null) {
                ButtonAction(
                    if (timers.records(show)) "Scheduled" else "Record",
                    { model.options(station, show) },
                )
            } else {
                null
            }
        LivePlayer(station, model.tuner, output, show?.title, record, prompt != null, model::changeChannel, back)
    }
    if (prompt != null) {
        RecordingQuestion(
            prompt,
            (prompt as? Question.Options)?.let { model.timers(it.station) },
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
            if (model.opening) WaitForTv() else Framed(frame) { CatalogLoading() }
        }

        TvPage.Unavailable -> {
            Framed(frame) { NoGuide(model::refresh) }
        }

        TvPage.Empty -> {
            Framed(frame) { NoChannelList() }
        }

        is TvPage.Guide -> {
            val tomorrow = today.plusDays(1)
            Framed(frame) {
                TvGuide(
                    page.stations,
                    now,
                    model.place,
                    model.bookings.values
                        .flatten()
                        .takeIf { model.bookings.isNotEmpty() },
                    { station ->
                        model.listings(station, today)?.let { it + model.listings(station, tomorrow).orEmpty() }
                    },
                    { station, later ->
                        model.load(station, today)
                        if (later) model.load(station, tomorrow)
                    },
                    model::select,
                    model::saved,
                    frame.onHome,
                    frame.toggleHome,
                )
            }
        }

        is TvPage.Saved -> {
            SavedRecordings(
                model.bookings.values.flatten(),
                page.items,
                { timer ->
                    model.bookings.entries
                        .firstOrNull { timer in it.value }
                        ?.key
                        ?.server
                },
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
internal fun Framed(
    frame: LiveTvFrame,
    content: @Composable () -> Unit,
) = CatalogFrame(frame.destinations, frame.selected, frame.onSelect, null, servers = frame.servers, content = content)

@Composable
private fun Back(
    back: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (showsBack()) PlayerButton(ButtonAction("Back", back, PlayerIcons.Back, iconOnly = true), modifier)
}

@Composable
internal fun NoGuide(retry: () -> Unit) =
    CatalogStatus(
        "Can’t reach the server",
        PlayerIcons.Offline,
        actions = listOf(ButtonAction("Try again", retry, primary = true)),
    )

@Composable
internal fun NoChannelList() = CatalogStatus("No channels on this server", PlayerIcons.LiveTv)

@Composable
internal fun WaitForTv() =
    PlayerBackground {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Loading() }
    }

/** A series rule can carry the title and time of an episode, which can have a booking of its own. */
private val Booking.row get() = "$rule $title $start"

@Composable
internal fun SavedRecordings(
    timers: List<Booking>,
    /** Null when finished recordings are in the library instead. */
    items: List<JellyfinRecording>?,
    /** Names a booking's server when the guide covers several. */
    server: (Booking) -> String?,
    canDelete: suspend (JellyfinRecording) -> Boolean,
    confirm: (Question) -> Unit,
    play: (String) -> Unit,
    back: () -> Unit,
    /** The row whose question just closed. It takes focus again if it's still listed. */
    asked: Any? = null,
) = PlayerBackground {
    val focus = remember { FocusRequester() }
    val rows = timers.map { it.row } + items.orEmpty().map { it.id }
    val target = rows.indexOf(asked)
    val focuses = target >= 0 || showsBack()
    val checkDelete by rememberUpdatedState(canDelete)
    Column(Modifier.fillMaxSize().catalogInsets(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Back(back, if (target < 0) Modifier.focusRequester(focus) else Modifier)
            PlayerText("Recordings", style = PlayerTheme.type.headline)
        }
        if (rows.isEmpty()) {
            LaunchedEffect(Unit) { if (focuses) focus.requestFocus() }
            CatalogStatus(if (items == null) "Nothing scheduled" else "No recordings", PlayerIcons.LiveTv)
            return@Column
        }
        // Each heading is a row, and so is the message under an empty one.
        val heading = if (target < timers.size) 1 else 2 + if (timers.isEmpty()) 1 else 0
        val list = rememberLazyListState(if (target < 0) 0 else target + heading)

        fun row(id: String) = if (id == rows.getOrNull(target)) Modifier.focusRequester(focus) else Modifier
        LaunchedEffect(Unit) {
            withFrameNanos {}
            if (focuses) focus.requestFocus()
        }
        LazyColumn(
            state = list,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(8.dp),
        ) {
            item { PlayerText("Scheduled", style = PlayerTheme.type.shelf) }
            if (timers.isEmpty()) item { PlayerText("Nothing scheduled") }
            items(timers) { timer ->
                WideRow({ confirm(Question.Cancel(timer)) }, row(timer.row).fillMaxWidth()) {
                    Column {
                        PlayerText(timer.title + if (timer.rule == RecordingRule.Series) " · Series" else "")
                        val details =
                            listOfNotNull(
                                timer.start?.dateTime(),
                                server(timer),
                                if (timer.refused) "Won’t record" else null,
                            )
                        if (details.isNotEmpty()) {
                            PlayerText(details.joinToString(" · "), style = PlayerTheme.type.label)
                        }
                    }
                }
            }
            if (items == null) return@LazyColumn
            item { PlayerText("Recorded", style = PlayerTheme.type.shelf) }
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
    val focuses = actions.isNotEmpty() || showsBack()
    LaunchedEffect(title) { if (focuses) focus.requestFocus() }
}

@Composable
internal fun RecordingQuestion(
    prompt: Question,
    timers: List<Booking>?,
    back: () -> Unit,
    confirm: (Question) -> Unit,
    record: (Question.Options, RecordingRule, Booking?) -> Unit,
    cancel: (Booking) -> Unit,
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

        is Question.NoTuner -> {
            TvMessage(
                "No tuner is free then",
                "${prompt.show.title} wasn’t scheduled.",
                back,
                listOf(ButtonAction("Recordings", saved)),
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
                "${prompt.station.label} · ${show.start.dateTime()} to ${show.end.clock()}" +
                    if (timer?.refused == true) " · Won’t record" else "",
                back,
                actions,
            )
        }

        is Question.Overlap -> {
            val show = prompt.options.show
            val other = prompt.clashes.singleOrNull()
            val title = if (other == null) "Several recordings overlap" else "Which recording should stay?"
            val caption = "${show.title} overlaps ${prompt.clashes.joinToString { it.title }}."
            val actions =
                if (other == null) {
                    listOf(keep, ButtonAction("Recordings", saved))
                } else {
                    listOf(
                        ButtonAction("Keep ${other.title}", back, primary = true),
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
                prompt.timer.title,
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
