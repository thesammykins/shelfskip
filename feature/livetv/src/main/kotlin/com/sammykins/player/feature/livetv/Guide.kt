package com.sammykins.player.feature.livetv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.ActionMenu
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.FilterChip
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcon
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.ToolbarButton
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.showsFocus
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.Booking
import com.sammykins.player.model.LiveChannel
import com.sammykins.player.model.Programme
import kotlinx.coroutines.isActive
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.floor
import kotlin.math.roundToInt

/** A programme narrower than this opens to [OPEN] while the viewer is on it. */
private val NARROW = 170.dp
private val OPEN = 180.dp..300.dp
private val GAP = 4.dp
private val GLOW = 24.dp

/** The corner every row in the guide has. */
private val Corner = RoundedCornerShape(16.dp)

/** The guide moves itself, so taking focus must not scroll it sideways as well. */
private val Still =
    object : BringIntoViewSpec {
        override fun calculateScrollDistance(
            offset: Float,
            size: Float,
            containerSize: Float,
        ) = 0f
    }

/** Every channel on one timeline, from the current half hour to the end of tomorrow. */
@Composable
internal fun TvGuide(
    stations: List<Station>,
    now: Instant,
    place: GuidePlace,
    /** Null when the viewer can't record. */
    timers: List<Booking>?,
    listings: (Station) -> List<Programme<*>>?,
    /** Reads a station's listings for today, and for tomorrow when that is true. */
    load: suspend (Station, Boolean) -> Unit,
    select: (Station, Programme<*>?) -> Unit,
    saved: () -> Unit,
    onHome: (LiveChannel<*>) -> Boolean,
    toggleHome: (LiveChannel<*>) -> Unit,
) {
    val minute = now.truncatedTo(ChronoUnit.MINUTES)
    val zone = ZoneId.systemDefault()
    val today = minute.atZone(zone).toLocalDate()
    val midnight = remember(today, zone) { today.plusDays(1).atStartOfDay(zone).toInstant() }
    val end = remember(today, zone) { today.plusDays(2).atStartOfDay(zone).toInstant() }
    val chip = remember { FocusRequester() }
    val rows = rememberLazyListState(place.station)
    val remote = !touch()
    DisposableEffect(place) {
        place.active = remote
        onDispose {}
    }
    val read by rememberUpdatedState(load)
    val ahead by remember(place) { derivedStateOf { place.ahead } }
    BackHandler(ahead) { place.back(minute) }

    fun blocks(station: Station) = listings(station)?.blocks(minute, end)

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val down =
            Modifier.onPreviewKeyEvent {
                val enter = it.key == Key.DirectionDown && it.type == KeyEventType.KeyDown
                if (enter) place.enter(rows.firstVisibleItemIndex, minute)
                enter
            }
        FlowRow(
            down.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerText("Live TV", Modifier.padding(end = 4.dp), style = PlayerTheme.type.headline, maxLines = 1)
            val evening = remember(today, zone) { today.atTime(LocalTime.of(20, 0)).atZone(zone).toInstant() }
            val morning =
                remember(midnight, zone) {
                    today
                        .plusDays(1)
                        .atTime(LocalTime.of(8, 0))
                        .atZone(zone)
                        .toInstant()
                }
            val shown by remember(place, midnight) {
                derivedStateOf {
                    when {
                        !place.ahead -> 0
                        place.from >= midnight -> 2
                        place.from >= evening -> 1
                        else -> null
                    }
                }
            }
            val times =
                buildList {
                    add(Triple(0, "Now", minute.halfHour()))
                    if (evening > minute.halfHour()) add(Triple(1, "Tonight", evening))
                    add(Triple(2, "Tomorrow", morning))
                }
            // Up from the guide needs a chip even when none is lit, such as this evening once Tonight has gone.
            val entry = if (times.any { it.first == shown }) shown else 0
            // A phone has room for the buttons only below the title, so Recordings goes beside it.
            val recordings: @Composable () -> Unit = {
                if (timers != null) ToolbarButton(PlayerIcons.Library, "Recordings", saved)
            }
            if (!remote) recordings()
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for ((index, label, time) in times) {
                    FilterChip(
                        label,
                        shown == index,
                        { place.jump(time, minute) },
                        if (index == entry) Modifier.focusRequester(chip) else Modifier,
                        horizontalPadding = if (remote) 16.dp else 12.dp,
                    )
                }
            }
            if (remote) recordings()
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val channels = (maxWidth * .17f).coerceIn(84.dp * density.fontScale, 170.dp * density.fontScale)
            val track = maxWidth - channels - 6.dp
            // Two hours across, unless the screen is too narrow to name an ordinary programme.
            val perMinute = maxOf(track / 120, 3.4.dp)
            // Before the rows compose, because each one asks which programme is in view.
            remember(place, minute, end, track, perMinute) { place.apply { fit(minute, end, track / perMinute) } }
            val lines =
                with(PlayerTheme.type) {
                    listOf(title, label) +
                        if (stations.any { it.server != null }) listOf(caption) else emptyList()
                }
            val height =
                with(density) {
                    maxOf(
                        if (remote) 62.dp else 50.dp,
                        lines.fold(12.dp) { sum, it ->
                            sum +
                                it.lineHeight.toDp()
                        },
                    )
                }
            val pixels by rememberUpdatedState(with(density) { perMinute.toPx() })
            val drag = remember(place) { ScrollableState { place.drag(it / pixels) * pixels } }
            LaunchedEffect(place, place.goal) {
                val goal = place.goal ?: return@LaunchedEffect
                try {
                    drag.animateScrollBy((goal - place.x) * pixels)
                } finally {
                    if (place.goal == goal) {
                        // A finger takes over from here. Opening a channel does not leave the guide halfway.
                        if (!isActive) place.x = goal
                        place.goal = null
                    }
                }
            }
            LaunchedEffect(place.asked) {
                if (place.active && rows.layoutInfo.visibleItemsInfo.none { it.index == place.station }) {
                    rows.scrollToItem(place.station)
                }
            }
            val keys =
                Modifier.onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val row = stations.getOrNull(place.station) ?: return@onPreviewKeyEvent false
                    when (event.key) {
                        Key.DirectionLeft, Key.DirectionRight -> {
                            place
                                .along(event.key == Key.DirectionRight, blocks(row).orEmpty(), minute)
                                .also { place.active = it }
                        }

                        Key.DirectionUp, Key.DirectionDown -> {
                            val next = place.station + if (event.key == Key.DirectionDown) 1 else -1
                            if (next in stations.indices) {
                                place.across(next, blocks(stations[next]).orEmpty(), minute)
                            } else if (next < 0) {
                                place.active = false
                                chip.requestFocus()
                            }
                            true
                        }

                        else -> {
                            false
                        }
                    }
                }
            Column(
                keys.scrollable(drag, Orientation.Horizontal, null, reverseDirection = true, bringIntoViewSpec = Still),
            ) {
                Ruler(place, minute, perMinute, Modifier.padding(start = channels + 6.dp, bottom = 4.dp))
                LazyColumn(
                    state = rows,
                    contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(stations) { index, station ->
                        val later by remember(place, midnight, track, perMinute) {
                            derivedStateOf { place.x + track / perMinute + 60 > place.minutes(midnight) }
                        }
                        LaunchedEffect(station, today, later) { read(station, later) }
                        val shows = listings(station)
                        val blocks = remember(shows, minute, end) { shows?.blocks(minute, end) }
                        val here = place.station == index
                        val target = if (here) place.block(blocks.orEmpty(), minute) else null
                        Row(Modifier.height(height), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ChannelCell(
                                station,
                                onHome(station.channel),
                                // Before anyone moves, wait for the listings instead of starting on the channel.
                                Modifier.width(channels).fillMaxHeight().guideFocus(
                                    place,
                                    here && target == null && (blocks != null || place.asked > 0),
                                ) { place.stand(index, null, minute) },
                            ) { toggleHome(station.channel) }
                            if (blocks == null) {
                                Loading(Modifier.padding(18.dp))
                            } else {
                                Track(
                                    blocks,
                                    target,
                                    place,
                                    perMinute,
                                    Modifier.weight(1f).fillMaxHeight(),
                                ) { block, open, focus ->
                                    val narrow =
                                        perMinute * (place.minutes(block.end) - place.minutes(block.start)) < NARROW
                                    ProgrammeCell(
                                        station,
                                        block,
                                        place,
                                        minute,
                                        perMinute,
                                        block.show != null && timers.orEmpty().records(block.show),
                                        open,
                                        focus.guideFocus(place, block == target) { place.stand(index, block, minute) },
                                    ) {
                                        if (!remote && narrow && !open && block.start > minute) {
                                            place.open(index, block, minute)
                                        } else {
                                            select(station, block.show)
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

/** Takes focus when the guide moves to this [target], and tells the guide when focus gets here another way. */
@Composable
private fun Modifier.guideFocus(
    place: GuidePlace,
    target: Boolean,
    reached: () -> Unit,
): Modifier {
    val focus = remember { FocusRequester() }
    val asked = place.asked
    LaunchedEffect(target, asked) { if (target && place.active && place.asked == asked) focus.requestFocus() }
    val wanted by rememberUpdatedState(target)
    val tell by rememberUpdatedState(reached)
    return focusRequester(focus).onFocusChanged {
        if (it.isFocused) {
            if (!wanted) tell()
            place.active = true
        }
    }
}

/** The half hours across the top, with the time now over them. */
@Composable
private fun Ruler(
    place: GuidePlace,
    now: Instant,
    perMinute: Dp,
    modifier: Modifier = Modifier,
) {
    val locale = LocalLocale.current.platformLocale
    val clock = remember(locale) { shortClock(locale) }
    val first by remember(place) { derivedStateOf { floor(place.x / 30).toInt() } }
    val at = place.minutes(now)
    Layout(
        {
            for (i in first..first + 10) {
                key(i) {
                    PlayerText(
                        now
                            .halfHour()
                            .plusSeconds(
                                ((i * 30 - place.minutes(now.halfHour())) * 60).toLong(),
                            ).clock(clock),
                        style = PlayerTheme.type.label,
                        color = PlayerTheme.colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            PlayerText(
                now.clock(clock),
                Modifier.background(PlayerTheme.colors.primary, CircleShape).padding(horizontal = 8.dp),
                style = PlayerTheme.type.label,
                color = PlayerTheme.colors.onPrimary,
                maxLines = 1,
            )
        },
        modifier.fillMaxWidth().clearAndSetSemantics {}.drawWithContent {
            clipRect(left = -GLOW.toPx()) { this@drawWithContent.drawContent() }
        },
    ) { labels, constraints ->
        val placed = labels.map { it.measure(Constraints()) }
        val pill = placed.last()
        layout(constraints.maxWidth, placed.maxOf { it.height }) {
            val x = place.x
            val left = ((at - x) * perMinute.toPx()).roundToInt() - pill.width / 2
            val shows = left + pill.width / 2 >= 0
            placed.dropLast(1).forEachIndexed { i, label ->
                val start = (((first + i) * 30 - x) * perMinute.toPx()).roundToInt()
                val covered = shows && start < left + pill.width + 6 && start + label.width + 6 > left
                if (start >= 0 && !covered) label.placeRelative(start, 0)
            }
            if (shows) pill.placeRelative(left, 0)
        }
    }
}

/**
 * One channel's programmes. The earliest shrinks as it scrolls off, so its name stays readable, and a long one stops
 * just past the right edge, so it doesn't swell when focused.
 */
@Composable
private fun Track(
    blocks: List<Block>,
    target: Block?,
    place: GuidePlace,
    perMinute: Dp,
    modifier: Modifier = Modifier,
    cell: @Composable (Block, Boolean, Modifier) -> Unit,
) {
    val half by remember(place) { derivedStateOf { floor(place.x / 30) * 30 } }
    var focused by remember { mutableStateOf<String?>(null) }
    val drawn = showsFocus()
    BoxWithConstraints(modifier) {
        val span = maxWidth / perMinute
        val near =
            blocks.filter {
                it == target || (place.minutes(it.end) > half - 30 && place.minutes(it.start) < half + span + 60)
            }

        fun open(block: Block) =
            block == target && (place.opened || (drawn && focused == block.id)) &&
                perMinute * (place.minutes(block.end) - place.minutes(block.start)) < NARROW
        Layout(
            {
                for (block in near) {
                    key(block.id) {
                        cell(
                            block,
                            open(block),
                            Modifier.onFocusChanged {
                                if (it.isFocused) {
                                    focused = block.id
                                } else if (focused == block.id) {
                                    focused = null
                                }
                            },
                        )
                    }
                }
            },
            Modifier.fillMaxSize().drawWithContent {
                val glow = GLOW.toPx()
                clipRect(-glow, -glow, size.width, size.height + glow) { this@drawWithContent.drawContent() }
            },
        ) { cells, constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val placed =
                cells.mapIndexed { i, cell ->
                    val block = near[i]
                    val from = ((place.minutes(block.start) - place.x) * perMinute.toPx()).roundToInt()
                    val to = ((place.minutes(block.end) - place.x) * perMinute.toPx() - GAP.toPx()).roundToInt()
                    val gone = to < 6.dp.roundToPx()
                    val left = maxOf(from, 0)
                    val size = (minOf(to, width + GLOW.roundToPx()) - left).coerceAtLeast(2.dp.roundToPx())
                    when {
                        gone -> {
                            val away = cell.measure(Constraints.fixed(6.dp.roundToPx(), height))
                            Triple(away, -away.width - 2 * GLOW.roundToPx(), 0f)
                        }

                        open(block) && left < width -> {
                            val wide =
                                cell.measure(
                                    Constraints(
                                        maxOf(size, OPEN.start.roundToPx()),
                                        maxOf(size, OPEN.endInclusive.roundToPx()),
                                        height,
                                        height,
                                    ),
                                )
                            Triple(wide, minOf(left, width - wide.width).coerceAtLeast(0), 1f)
                        }

                        else -> {
                            Triple(cell.measure(Constraints.fixed(size, height)), left, 0f)
                        }
                    }
                }
            layout(width, height) { placed.forEach { (cell, left, over) -> cell.placeRelative(left, 0, over) } }
        }
    }
}

/**
 * The channel's own button adds it to Home or takes it off, from a small menu on a touch screen. The house shows
 * on channels that are on Home and on the one a remote is pointing at.
 */
@Composable
private fun ChannelCell(
    station: Station,
    onHome: Boolean,
    modifier: Modifier = Modifier,
    toggle: () -> Unit,
) {
    val channel = station.channel
    val isTouch = touch()
    var focused by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val pointed = focused && !isTouch && showsFocus()
    if (menu) {
        val label = if (onHome) "Remove from Home" else "Show on Home"
        val icon = if (onHome) PlayerIcons.HomeOutline else PlayerIcons.Home
        ActionMenu(station.label, listOf(ButtonAction(label, toggle, icon)), station.server) { menu = false }
    }
    WideRow(
        { if (isTouch) menu = true else toggle() },
        modifier.onFocusChanged { focused = it.isFocused }.semantics {
            if (isTouch) {
                contentDescription =
                    listOfNotNull(station.label, station.server, "On Home".takeIf { onHome }).joinToString()
            } else {
                contentDescription = listOfNotNull("Show ${station.label} on Home", station.server).joinToString()
                toggleableState = ToggleableState(onHome)
            }
        },
        verticalPadding = 0.dp,
        horizontalPadding = if (isTouch) 8.dp else 14.dp,
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlayerText(
                    channel.number.ifBlank { channel.name },
                    Modifier.weight(1f),
                    style = PlayerTheme.type.title,
                    maxLines = 1,
                )
                if (onHome) {
                    PlayerIcon(PlayerIcons.Home, null, Modifier.size(20.dp))
                } else if (pointed) {
                    PlayerIcon(PlayerIcons.HomeOutline, null, Modifier.size(20.dp).alpha(0.6f))
                }
            }
            if (channel.number.isNotBlank() && channel.name != channel.number) {
                PlayerText(channel.name, style = PlayerTheme.type.label, maxLines = 1)
            }
            station.server?.let { PlayerText(it, style = PlayerTheme.type.caption, maxLines = 1) }
        }
    }
}

@Composable
private fun ProgrammeCell(
    station: Station,
    block: Block,
    place: GuidePlace,
    now: Instant,
    perMinute: Dp,
    scheduled: Boolean,
    open: Boolean,
    modifier: Modifier = Modifier,
    select: () -> Unit,
) {
    val live = block.start <= now
    val title = block.show?.title ?: "Watch live"
    val spoken = if (live) "Now" else block.start.clock()
    var focused by remember { mutableStateOf(false) }
    val lit = focused && showsFocus()
    val gone = PlayerTheme.colors.secondaryContainer
    val left = PlayerTheme.colors.surfaceContainerHigh
    WideRow(
        select,
        modifier
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                contentDescription = "${station.label}, $spoken, $title" + if (scheduled) ", scheduled" else ""
            },
        verticalPadding = 0.dp,
        horizontalPadding = 0.dp,
    ) {
        val fill =
            Modifier.fillMaxSize().drawBehind {
                if (!live || lit) return@drawBehind
                drawRect(left)
                val past = (place.minutes(now) - maxOf(place.x, place.minutes(block.start))) * perMinute.toPx()
                if (past > 0) drawRect(gone, size = Size(past.coerceAtMost(size.width), size.height))
            }
        val ring =
            if (lit) {
                Modifier
            } else {
                Modifier
                    .background(
                        left,
                        Corner,
                    ).border(2.dp, PlayerTheme.colors.primary, Corner)
            }
        val raised = Modifier.fillMaxHeight().widthIn(min = OPEN.start).then(ring)
        Box(if (open) raised else fill, contentAlignment = Alignment.CenterStart) {
            Column(Modifier.unlessThin().padding(horizontal = if (open) 14.dp else 10.dp)) {
                PlayerText(if (scheduled) "● $title" else title, style = PlayerTheme.type.body, maxLines = 1)
                if (block.show != null && (open || !touch())) {
                    val locale = LocalLocale.current.platformLocale
                    val clock = remember(locale) { shortClock(locale) }
                    PlayerText(
                        "${block.show.start.clock(clock)} to ${block.show.end.clock()}",
                        style = PlayerTheme.type.caption,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** A few cut-off letters say less than nothing. */
private fun Modifier.unlessThin() =
    layout { content, constraints ->
        if (constraints.maxWidth < 52.dp.roundToPx()) {
            layout(constraints.minWidth, constraints.minHeight) {}
        } else {
            val placed = content.measure(constraints)
            layout(placed.width, placed.height) { placed.place(0, 0) }
        }
    }

/** The viewer's own clock without am or pm, which the ruler has no room for. */
private fun shortClock(locale: Locale): DateTimeFormatter {
    val pattern =
        DateTimeFormatterBuilder.getLocalizedDateTimePattern(
            null,
            FormatStyle.SHORT,
            IsoChronology.INSTANCE,
            locale,
        )
    return DateTimeFormatter.ofPattern(
        pattern.replace(Regex("[aB]"), "").trim { it.isWhitespace() || it == ' ' },
        locale,
    )
}

private fun Instant.clock(format: DateTimeFormatter): String = format.format(atZone(ZoneId.systemDefault()))
