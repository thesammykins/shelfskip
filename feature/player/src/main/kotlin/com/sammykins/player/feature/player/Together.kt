package com.sammykins.player.feature.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CheckRow
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.Timeline
import com.sammykins.player.core.designsystem.time
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.PlaybackState
import com.sammykins.player.plex.TogetherSession
import com.sammykins.player.plex.TogetherState
import kotlinx.coroutines.delay

@Composable
internal fun TogetherRoute(
    party: PartyModel,
    output: PlaybackOutput,
    change: () -> Unit,
    browse: () -> Unit,
    exit: () -> Unit,
) {
    val model = party.together
    val page = model.page
    val session = model.session
    val room =
        when (page) {
            is TogetherPage.Lobby -> page.room
            is TogetherPage.Video -> page.room
            else -> null
        }
    var confirming by remember(room) { mutableStateOf(false) }
    val back = {
        if (confirming) {
            confirming = false
        } else if (page is TogetherPage.Finished) {
            model.end(page.room, exit)
        } else if (room != null) {
            confirming = true
        } else {
            model.back(exit)
        }
    }
    BackHandler(onBack = back)
    LaunchedEffect(model) { if (model.page == TogetherPage.Home) model.enter() }
    val owner = room?.owner == model.member && room != null
    val leave = ButtonAction(if (owner) "End party" else "Leave", back)
    if (page is TogetherPage.Video && session != null) {
        TogetherVideo(party, output, page, session, confirming, leave)
    } else if (!confirming) {
        when (page) {
            TogetherPage.Home -> {
                TogetherHome(browse, model::invitations, change)
            }

            TogetherPage.Loading -> {
                PartyPanel { Heading("Connecting to Plex…") }
            }

            is TogetherPage.Finished -> {
                PartyPanel {
                    Heading("Playback finished")
                    Actions(listOf(ButtonAction(if (page.room.owner == model.member) "End party" else "Leave", back)))
                }
            }

            is TogetherPage.Problem -> {
                PartyPanel {
                    Heading(page.message)
                    Actions(
                        listOf(
                            ButtonAction("Try again", page.retry),
                            ButtonAction("Use self-hosted once", party::selfHostedOnce),
                            ButtonAction("Back", back),
                        ),
                    )
                    if (session == null) PlayerButton(ButtonAction("Change preference", change))
                }
            }

            is TogetherPage.Invitations -> {
                PartyPanel {
                    Heading(if (page.rooms.isEmpty()) "No invitations yet" else "Plex Watch Together")
                    Actions(
                        page.rooms.map { invitation ->
                            val host = invitation.users.firstOrNull { it.id == invitation.owner }
                            val label = listOfNotNull(invitation.title, host?.name).joinToString(" · ")
                            ButtonAction(label, { model.join(invitation) })
                        } + listOf(ButtonAction("Refresh", model::invitations), ButtonAction("Back", back)),
                    )
                }
            }

            is TogetherPage.Invite -> {
                InviteFriends(page, back)
            }

            is TogetherPage.Lobby -> {
                if (session != null) {
                    val state by session.state.collectAsState()
                    val ready by session.readiness.collectAsState()
                    val guests = page.room.users.joinToString(" · ") { if (it.id == model.member) "You" else it.name }
                    val start = { model.watch(page.room, party.quality) }
                    val actions =
                        when (state) {
                            TogetherState.Connecting -> {
                                listOf(leave)
                            }

                            TogetherState.Disconnected -> {
                                listOf(ButtonAction("Reconnect", { model.join(page.room) }), leave)
                            }

                            is TogetherState.Playback -> {
                                buildList {
                                    add(ButtonAction("Start watching", start, PlayerIcons.Play, primary = true))
                                    if (owner) add(ButtonAction("Invite friends", { model.invite(null, page.room) }))
                                    add(leave)
                                }
                            }
                        }
                    val status =
                        when (state) {
                            TogetherState.Connecting -> "Connecting…"
                            TogetherState.Disconnected -> "Lost connection to Plex"
                            else -> "${ready.values.count { it }} of ${page.room.users.size} ready"
                        }
                    TogetherLobby(page.room.title, guests, status, actions)
                }
            }

            is TogetherPage.Video -> {
                Unit
            }
        }
    }
    if (confirming && room != null) {
        PartyPanel {
            Heading(if (owner) "End the party for everyone?" else "Leave the party?")
            Actions(
                listOf(
                    ButtonAction("Stay", back),
                    ButtonAction(leave.label, {
                        confirming = false
                        model.end(room, exit)
                    }),
                ),
            )
        }
    }
}

@Composable
internal fun TogetherLobby(
    title: String,
    guests: String,
    status: String,
    actions: List<ButtonAction>,
) {
    PartyPanel {
        Heading(title)
        PlayerText(guests)
        PlayerText(status)
        Actions(actions)
    }
}

@Composable
internal fun TogetherHome(
    browse: () -> Unit,
    invitations: () -> Unit,
    change: () -> Unit,
) {
    PartyPanel {
        Heading("Plex Watch Together")
        Actions(
            listOf(
                ButtonAction("Choose a movie or episode", browse, primary = true),
                ButtonAction("Invitations", invitations),
            ),
        )
        PlayerButton(ButtonAction("Change preference", change))
    }
}

@Composable
internal fun InviteFriends(
    page: TogetherPage.Invite,
    back: () -> Unit,
) {
    var selected by remember(page) { mutableStateOf(emptySet<Long>()) }
    val actions = remember { FocusRequester() }
    PartyPanel {
        Heading("Invite Plex friends")
        PlayerText(page.title)
        if (page.friends.isEmpty()) PlayerText("No other Plex friends to invite")
        if (page.friends.isNotEmpty()) {
            val first = remember { FocusRequester() }
            // Below a centred row, Back is nearer than Invite. Leaving would drop the ticked friends.
            Column(
                Modifier
                    .focusProperties {
                        onExit = { if (requestedFocusDirection == FocusDirection.Down) actions.requestFocus() }
                    }.focusGroup(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                page.friends.forEachIndexed { index, friend ->
                    val checked = friend.id in selected
                    CheckRow(
                        friend.name,
                        checked,
                        { selected = if (checked) selected - friend.id else selected + friend.id },
                        if (index == 0) Modifier.focusRequester(first) else Modifier,
                    )
                }
            }
            if (!touch()) LaunchedEffect(Unit) { first.requestFocus() }
        }
        Actions(
            buildList {
                if (selected.isNotEmpty()) {
                    add(ButtonAction("Invite ${selected.size}", { page.send(selected) }, primary = true))
                }
                add(ButtonAction("Back", back))
            },
            focus = !touch() && page.friends.isEmpty(),
            first = actions,
        )
    }
}

@Composable
private fun TogetherVideo(
    party: PartyModel,
    output: PlaybackOutput,
    page: TogetherPage.Video,
    session: TogetherSession,
    confirming: Boolean,
    leave: ButtonAction,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = LocalView.current
    DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
    var player by remember { mutableStateOf<PartyPlayback?>(null) }
    LaunchedEffect(owner, session) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val playback = PartyPlayback(context, party.server, output, page.original, 0)
            player = playback
            try {
                playback.follow(session)
                if (playback.engine.state.value == PlaybackState.Ended) {
                    party.together.finished(page.room)
                    return@repeatOnLifecycle
                }
                val message =
                    when {
                        session.state.value == TogetherState.Disconnected -> "Lost connection to Plex"
                        else -> "Couldn’t play this original"
                    }
                party.together.problem(message, page.room)
            } finally {
                player = null
                playback.close()
            }
        }
    }
    val engine = player?.engine ?: return
    SeriesAudioPrompt(engine)
    val state by session.state.collectAsState()
    val playback = state as? TogetherState.Playback ?: return
    val ready by session.readiness.collectAsState()
    var tracks by remember { mutableStateOf(false) }
    var hidden by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(!page.startWhenReady) }
    LaunchedEffect(ready, playback.paused) {
        if (!playback.paused) started = true
        if (!started && page.room.owner == party.together.member && page.room.users.all { ready[it.id] == true }) {
            session.control(false)
        }
    }
    // A pause brings the controls back, so pressing Play leaves them up for their usual time.
    LaunchedEffect(playback.paused) { if (playback.paused) hidden = false }
    val duration = (engine.durationMs ?: page.original.details.title.durationMs).coerceAtLeast(1)
    val idle = remember { IdleControls() }
    idle.Timer(!playback.paused && !tracks && !confirming && !hidden, 4000) { hidden = true }
    Box(Modifier.fillMaxSize().then(idle.watch)) {
        engine.Video()
        if (confirming) return@Box
        if (tracks) {
            TrackSheet(engine.tracks, TrackKind.Both, { track ->
                if (track == null) {
                    engine.subtitlesOff()
                } else if (track in engine.tracks) {
                    engine.select(track)
                }
                tracks = false
            }, title = "Your tracks") { tracks = false }
            BackHandler { tracks = false }
        } else if (hidden && !playback.paused) {
            HiddenControls(
                PartySkip(duration, { (session.state.value as? TogetherState.Playback ?: playback).positionMs }) {
                    session.control(playback.paused, it)
                },
            ) { hidden = false }
        } else {
            var position by remember { mutableLongStateOf(playback.positionMs) }
            LaunchedEffect(playback) {
                position = playback.positionMs
                while (!playback.paused) {
                    delay(200)
                    position = playback.positionMs
                }
            }
            val guests = page.room.users.filter { it.id != party.together.member && ready.containsKey(it.id) }
            TogetherControls(page.room.title, guests.joinToString { it.name }, playback.paused, position, duration, {
                session.control(!playback.paused)
            }, {
                idle.restart()
                session.control(playback.paused, it)
            }, { tracks = true }, leave)
            if (!playback.paused) BackHandler { hidden = true }
        }
    }
}

@Composable
internal fun TogetherControls(
    title: String,
    guests: String,
    paused: Boolean,
    position: Long,
    duration: Long,
    toggle: () -> Unit,
    seek: (Long) -> Unit,
    tracks: () -> Unit,
    leave: ButtonAction,
) {
    var preview by remember { mutableStateOf<Long?>(null) }
    val shown = (preview ?: position).coerceIn(0, duration)
    PartyPanel {
        if (guests.isNotBlank()) PlayerText("Watching with $guests")
        Heading(title)
        PlayerText("${time(shown)} / ${time(duration)}")
        Timeline(
            shown / duration.toFloat(),
            position / duration.toFloat(),
            !paused,
            emptyList(),
            toggle,
            modifier =
                Modifier.onPreviewKeyEvent {
                    val step =
                        when (it.key) {
                            Key.DirectionLeft -> -10000L
                            Key.DirectionRight -> 10000L
                            else -> return@onPreviewKeyEvent false
                        }
                    if (it.type == KeyEventType.KeyDown) {
                        preview = (shown + step).coerceIn(0, duration - 1)
                    } else {
                        preview?.let(seek)
                        preview = null
                    }
                    true
                },
            onPick = { fraction, done ->
                val target = (fraction * duration).toLong().coerceIn(0, duration - 1)
                preview = if (done) null else target
                if (done) seek(target)
            },
            onCancelPick = { preview = null },
        )
        Actions(
            listOf(
                ButtonAction(
                    if (paused) "Play" else "Pause",
                    toggle,
                    if (paused) PlayerIcons.Play else PlayerIcons.Pause,
                    true,
                ),
                ButtonAction("Audio & subtitles", tracks, PlayerIcons.Audio),
                leave,
            ),
            focus = true,
        )
    }
}
