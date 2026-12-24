package com.sammykins.player.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.sammykins.player.core.designsystem.MediaCard
import com.sammykins.player.core.designsystem.MediaProgress
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.model.GuideDay
import com.sammykins.player.model.Hub
import com.sammykins.player.model.LiveChannel
import com.sammykins.player.model.Programme
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The channels this viewer can watch. Home shows the ones they chose in the guide. */
class HomeLive(
    val channels: List<LiveChannel<*>>,
    val listings: (LiveChannel<*>, GuideDay) -> List<Programme<*>>,
    val onWatch: (LiveChannel<*>) -> Unit,
)

/** The chosen channels. [hub] gives them a place among the other shelves, with a title for each card. */
internal class LiveShelf(
    channels: List<LiveChannel<*>>,
    val now: () -> Instant,
    val airing: (String) -> Programme<*>?,
    val onWatch: (LiveChannel<*>) -> Unit,
) {
    private val byKey = channels.associateBy { it.key }
    val hub = Hub(LIVE_TV, "Live TV", channels.map { Title(it.key, it.name, 0, 0, TitleKind.Other) })

    fun channel(key: String) = byKey.getValue(key)
}

/** Live TV follows Continue Watching until the viewer moves it. */
internal fun List<Hub>.withLive(live: LiveShelf?): List<Hub> {
    if (live == null) return this
    return toMutableList().apply { add(indexOfFirst { it.id == CONTINUE_WATCHING } + 1, live.hub) }
}

/** A server with nothing else to suggest still has its channels. */
internal fun HomeState.withLive(live: LiveShelf?): HomeState =
    when {
        live == null -> this
        this is HomeState.Hubs -> HomeState.Hubs(hubs.withLive(live))
        this == HomeState.Empty -> HomeState.Hubs(listOf(live.hub))
        else -> this
    }

internal class LiveShelfModel : ViewModel() {
    private class Listing(
        val date: LocalDate,
        val read: Instant,
        val shows: List<Programme<*>>,
    )

    var now: Instant by mutableStateOf(Instant.now())
        private set
    private val listings = mutableStateMapOf<String, Listing>()
    private val readers = Semaphore(4)

    fun airing(key: String): Programme<*>? = listings[key]?.shows?.firstOrNull { it.airing(now) }

    /** Moves the clock on, then reads listings that are missing, from yesterday or an hour old. */
    suspend fun refresh(
        channels: List<LiveChannel<*>>,
        read: (LiveChannel<*>, GuideDay) -> List<Programme<*>>,
    ) {
        val at = Instant.now()
        now = at
        val zone = ZoneId.systemDefault()
        val today = at.atZone(zone).toLocalDate()
        coroutineScope {
            for (channel in channels) {
                val known = listings[channel.key]
                if (known?.date == today && known.read > at - Duration.ofHours(1)) continue
                launch {
                    val shows =
                        readers.withPermit {
                            withContext(Dispatchers.IO) {
                                runCatching { read(channel, GuideDay(today, zone)) }.getOrNull()
                            }
                        }
                    if (shows != null) listings[channel.key] = Listing(today, at, shows)
                }
            }
        }
    }
}

@Composable
internal fun rememberLiveShelf(
    live: HomeLive?,
    layout: HomeLayout,
): LiveShelf? {
    val channels =
        remember(live?.channels, layout.channels) {
            val known = live?.channels.orEmpty().associateBy { it.key }
            layout.channels.mapNotNull(known::get)
        }
    if (live == null || channels.isEmpty()) return null
    val model = viewModel { LiveShelfModel() }
    val current by rememberUpdatedState(live)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(model, channels, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                model.refresh(channels, current.listings)
                delay(30_000)
            }
        }
    }
    return remember(model, channels) { LiveShelf(channels, { model.now }, model::airing) { current.onWatch(it) } }
}

/** A channel has no artwork, so the card itself says what is on. */
@Composable
internal fun ChannelCard(
    channel: LiveChannel<*>,
    show: Programme<*>?,
    now: Instant,
    width: Dp,
    onOpen: () -> Unit,
    onFocus: () -> Unit,
    modifier: Modifier = Modifier,
    focusModifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val title = show?.title ?: "Watch live"
    val left = show?.let { "${(Duration.between(now, it.end).seconds + 59) / 60} min left" }
    val name = listOf(channel.number, channel.name).filter { it.isNotBlank() }.distinct()
    CardColumn(focused, true, width, modifier) {
        MediaCard(
            onClick = onOpen,
            modifier =
                focusModifier
                    .fillMaxWidth()
                    .semantics {
                        contentDescription =
                            listOfNotNull("Watch ${name.joinToString(" ")}", title, left).joinToString()
                    }.onFocusChanged {
                        focused = it.isFocused
                        if (focused) onFocus()
                    },
            aspectRatio = 16f / 9f,
        ) {
            Column(
                Modifier.fillMaxSize().padding(14.dp).clearAndSetSemantics {},
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f, fill = false)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlayerText(
                            name.first(),
                            style = PlayerTheme.type.label,
                            color = PlayerTheme.colors.primary,
                            maxLines = 1,
                        )
                        name.getOrNull(1)?.let {
                            PlayerText(
                                it,
                                style = PlayerTheme.type.label,
                                color = PlayerTheme.colors.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                    PlayerText(
                        title,
                        Modifier.padding(top = 6.dp),
                        style = PlayerTheme.type.title,
                        maxLines = 2,
                    )
                }
                if (show != null && left != null) {
                    Column {
                        PlayerText(
                            left,
                            style = PlayerTheme.type.caption,
                            color = PlayerTheme.colors.onSurfaceVariant,
                            maxLines = 1,
                        )
                        val elapsed = Duration.between(show.start, now).seconds.toFloat()
                        MediaProgress(
                            elapsed / Duration.between(show.start, show.end).seconds.coerceAtLeast(1),
                            Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
    }
}
