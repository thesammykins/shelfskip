package com.sammykins.player.feature.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sammykins.player.core.designsystem.ActionMenu
import com.sammykins.player.core.designsystem.Avatar
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CatalogFrame
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.panelScroll
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinSyncPlay
import com.sammykins.player.jellyfin.SyncPlayGroup
import com.sammykins.player.jellyfin.SyncPlayItem
import com.sammykins.player.jellyfin.SyncPlayState
import com.sammykins.player.playback.OriginalPlayback
import com.sammykins.player.playback.PlaybackState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private const val GROUPS_EVERY_MS = 10_000L

class SyncPlayModel(
    server: Jellyfin,
) : ViewModel() {
    private val session = server.syncPlay()
    private val groupName = "${server.userName}’s group"
    val state = session.state
    internal var groups by mutableStateOf<List<SyncPlayGroup>?>(null)
        private set
    internal var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    private fun request(block: suspend JellyfinSyncPlay.() -> Unit) {
        viewModelScope.launch {
            try {
                session.block()
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed = true
            }
        }
    }

    internal fun refresh() = request { this@SyncPlayModel.groups = groups() }

    internal fun enter(group: SyncPlayGroup?) {
        if (busy) return
        busy = true
        request {
            try {
                if (group == null) create(viewModelScope, groupName) else join(viewModelScope, group.id)
            } finally {
                busy = false
            }
        }
    }

    fun leave() = request { this.leave() }

    fun queue(
        ids: List<String>,
        positionMs: Long,
    ) = request { setQueue(ids, 0, positionMs) }

    /** Back out of the group's video. With the server unreachable there is no group to stop, so leave it. */
    fun stop() = request { if (state.value is SyncPlayState.InGroup) this.stop() else this.leave() }

    internal fun play(playing: Boolean) = request { if (playing) play() else pause() }

    internal fun seek(positionMs: Long) = request { this.seek(positionMs) }

    internal fun next(item: SyncPlayItem) = request { this.next(item) }

    internal fun select(item: SyncPlayItem) = request { this.select(item) }

    internal suspend fun follow(
        item: SyncPlayItem,
        engine: OriginalPlayback,
    ) {
        var acknowledged: Pair<Long, Boolean>? = null
        var aligned = -1L
        var lastSeek = 0L
        try {
            while (true) {
                val snapshot = state.value as? SyncPlayState.InGroup
                val timeline = snapshot?.timeline
                if (snapshot == null || snapshot.item != item || timeline == null) {
                    if (engine.playWhenReady) engine.pause()
                    acknowledged = null
                } else {
                    val now = System.nanoTime()
                    val target = timeline.positionAt(now).coerceAtMost(engine.durationMs ?: Long.MAX_VALUE)
                    val playing = timeline.playing && now >= timeline.atNanos
                    val playback = engine.state.value
                    if (playback == PlaybackState.Ended) {
                        if (snapshot.queue.indexOf(item) < snapshot.queue.lastIndex) next(item) else stop()
                        return
                    }
                    if (playback is PlaybackState.Failed || playback == PlaybackState.CannotShowHdrCorrectly) {
                        return
                    }
                    val loading = playback == PlaybackState.Loading
                    val drift = abs(engine.positionMs - target)
                    val preparing = aligned != snapshot.prepare
                    val correct =
                        !loading && drift > (if (preparing || !playing) 150 else 500) &&
                            (preparing || now - lastSeek > 1_000_000_000)
                    if (engine.playWhenReady && (!playing || correct)) engine.pause()
                    if (correct) {
                        engine.seekTo(target)
                        lastSeek = now
                    }
                    if (!loading) aligned = snapshot.prepare
                    val buffering = loading || correct
                    val status = snapshot.prepare to buffering
                    if (status != acknowledged) {
                        try {
                            session.ready(item, engine.positionMs, engine.playWhenReady, buffering)
                            acknowledged = status
                        } catch (_: java.io.IOException) {
                            // The connection can fail between sampling the state and reporting readiness.
                            delay(250)
                            continue
                        }
                    }
                    if (playing && !buffering && !engine.playWhenReady) engine.play()
                }
                delay(40)
            }
        } finally {
            engine.pause()
        }
    }
}

@Composable
fun SyncPlayRoute(
    model: SyncPlayModel,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    browse: () -> Unit,
) {
    val state by model.state.collectAsState()
    LaunchedEffect(state is SyncPlayState.InGroup, state is SyncPlayState.Waiting) {
        while (state !is SyncPlayState.InGroup && state !is SyncPlayState.Waiting) {
            model.refresh()
            delay(GROUPS_EVERY_MS)
        }
    }
    CatalogFrame(destinations, selected, onSelect, poster = null) {
        SyncPlayLobby(state, model.groups, model.busy, model.failed, model::enter, model::refresh, model::leave, browse)
    }
}

@Composable
private fun SyncPlayLobby(
    state: SyncPlayState,
    groups: List<SyncPlayGroup>?,
    busy: Boolean,
    failed: Boolean,
    enter: (SyncPlayGroup?) -> Unit,
    refresh: () -> Unit,
    leave: () -> Unit,
    browse: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    val joined = state as? SyncPlayState.InGroup
    val waiting = busy || state is SyncPlayState.Waiting
    if (!touch() && !waiting) {
        LaunchedEffect(joined?.group?.id, groups?.firstOrNull()?.id) { focus.requestFocus() }
    }
    Column(
        Modifier.fillMaxSize().panelScroll().padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PlayerText(joined?.group?.name ?: "Jellyfin SyncPlay", style = PlayerTheme.type.headline)
        when {
            waiting -> {
                PlayerText("Connecting…")
                if (!busy) PlayerButton(ButtonAction("Leave group", leave))
            }

            joined != null -> {
                val members = joined.group.participants
                Row(
                    Modifier.semantics(mergeDescendants = true) {
                        contentDescription = "In this group: ${members.joinToString()}"
                    },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    members.take(5).forEachIndexed {
                        index,
                        name,
                        ->
                        Avatar(name.take(1), size = 40.dp, variant = index)
                    }
                }
                PlayerButton(
                    ButtonAction("Choose something to watch", browse, primary = true),
                    Modifier.focusRequester(focus),
                )
                PlayerButton(ButtonAction("Leave group", leave))
            }

            else -> {
                val broken = failed || state is SyncPlayState.Rejected
                if (broken) PlayerText("Couldn’t connect to SyncPlay.")
                val found = groups.orEmpty()
                found.forEachIndexed { index, group ->
                    val spoken = "Join ${group.name}, with ${group.participants.joinToString()}"
                    WideRow(
                        { enter(group) },
                        Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = spoken }
                            .then(if (index == 0) Modifier.focusRequester(focus) else Modifier),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(
                                group.participants
                                    .firstOrNull()
                                    .orEmpty()
                                    .take(1),
                                size = 40.dp,
                                variant = index,
                            )
                            PlayerText(group.name, Modifier.weight(1f))
                        }
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlayerButton(
                        ButtonAction("Start a group", { enter(null) }, primary = found.isEmpty()),
                        if (found.isEmpty()) Modifier.focusRequester(focus) else Modifier,
                    )
                    if (broken) {
                        PlayerButton(ButtonAction("Refresh", refresh))
                    } else {
                        var more by remember { mutableStateOf(false) }
                        PlayerButton(
                            ButtonAction("More SyncPlay options", { more = true }, PlayerIcons.More, iconOnly = true),
                        )
                        if (more) {
                            ActionMenu("SyncPlay", listOf(ButtonAction("Refresh groups", refresh))) { more = false }
                        }
                    }
                }
            }
        }
    }
}

@Preview(widthDp = 400, heightDp = 800)
@Composable
private fun SyncPlayPhone() {
    PlayerTheme(input = Input.Touch) {
        SyncPlayPreview(SyncPlayState.Disconnected)
    }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun SyncPlayTv() {
    PlayerTheme {
        val group = SyncPlayGroup("one", "Film night", listOf("Jo", "Sam"))
        SyncPlayPreview(SyncPlayState.InGroup(group))
    }
}

@Composable
private fun SyncPlayPreview(state: SyncPlayState) {
    val tabs =
        listOf(
            NavDestination("Home", PlayerIcons.Home),
            NavDestination("Library", PlayerIcons.Library),
            NavDestination("Search", PlayerIcons.Search),
            NavDestination("Jellyfin SyncPlay", PlayerIcons.Party),
        )
    CatalogFrame(tabs, tabs.lastIndex, {}, poster = null) {
        val groups = listOf(SyncPlayGroup("one", "Film night", listOf("Jo")))
        SyncPlayLobby(state, groups, false, false, {}, {}, {}, {})
    }
}
