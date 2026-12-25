package com.sammykins.quest

import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.time
import com.sammykins.player.feature.player.PlaybackRemote
import kotlinx.coroutines.delay
import metavrx.uiset.compose.button.Button
import metavrx.uiset.compose.button.ButtonStyle
import metavrx.uiset.compose.theme.UiSetTheme

internal enum class Placement { Free, Wall, Follow }

internal const val REMOTE_DP_PER_METRE = 2400f
internal const val REMOTE_WIDTH = 0.12f
internal const val REMOTE_HEIGHT = 0.25f

internal enum class Dock(
    val label: String,
    val x: Float,
) {
    Left("Left arm", -0.32f),
    Centre("Centre", 0f),
    Right("Right arm", 0.32f),
}

private const val SEAT_LIMIT_CM = 30

internal data class Seat(
    val upright: Boolean = true,
    val heightCm: Int = 0,
    val forwardCm: Int = 0,
)

internal enum class Space(
    val label: String,
) {
    Home("Passthrough"),
    Cinema("Cinema"),
    Linus("Theatre"),
    Lounge("Living room"),
    Gold("Gold Class"),
    Imax("IMAX"),
}

internal class CinemaSession(
    private val preferences: SharedPreferences? = null,
    val film: StereoFilm = StereoFilm(null),
    requestAccess: () -> Unit = {},
) {
    val reality = Reality(preferences, requestAccess)
    var formats by mutableStateOf(false)
    var leaveRequested = false
    var browsing by mutableStateOf(false)
    var setup by mutableStateOf(false)
    var roomControl by mutableStateOf(false)
    var space by mutableStateOf(Space.Home)
    private val saved = preferences?.all.orEmpty()

    private fun adjustment(key: String) = (saved[key] as? Int)?.coerceIn(-SEAT_LIMIT_CM, SEAT_LIMIT_CM) ?: 0

    var seat by mutableStateOf(Seat(saved["upright"] as? Boolean ?: true, adjustment("height"), adjustment("forward")))
    var firstSeat by mutableStateOf(saved["upright"] !is Boolean)

    fun saveSeat() {
        preferences?.edit {
            putBoolean("upright", seat.upright)
            putInt("height", seat.heightCm)
            putInt("forward", seat.forwardCm)
        }
        firstSeat = false
        setup = false
    }

    var dock by mutableStateOf(Dock.Centre)
    var autoDim by mutableStateOf(true)
    var house by mutableFloatStateOf(1f)
    var inProgress by mutableStateOf(false)
    val houseTarget get() = if (blackout || (autoDim && inProgress)) 0f else house
    var aisle by mutableStateOf(true)
    var glow by mutableFloatStateOf(0.65f)
    var fire by mutableFloatStateOf(0.8f)
    var blackout by mutableStateOf(false)
    var center = false
    var snap = false
    var touching = false
    var gripOffset = Offset.Zero
    var browseOffset = Offset.Zero
    var parked by mutableStateOf(false)
    var light by mutableIntStateOf(76)
    var size by mutableFloatStateOf(1f)
    var mode by mutableStateOf(Placement.Free)
    var error by mutableStateOf<String?>(null)
}

internal fun PlaybackRemote.Controls.skip(ms: Long) = seek(durationMs - remainingMs() + ms)

@Composable
internal fun CinemaRemote(
    session: CinemaSession,
    control: PlaybackRemote.Controls?,
    pin: () -> Unit,
    close: () -> Unit,
) {
    var setup by session::setup
    var position by remember(control) { mutableLongStateOf(0L) }
    val duration = control?.durationMs ?: 0L
    LaunchedEffect(control) {
        while (control != null) {
            position = (duration - control.remainingMs()).coerceAtLeast(0)
            delay(500)
        }
    }
    UiSetTheme {
        Column(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(54.dp))
                .background(Brush.verticalGradient(listOf(Color(0xff353941), Color(0xff15171c))))
                .padding(horizontal = 18.dp, vertical = 10.dp)
                .pointerInput(session) {
                    try {
                        awaitEachGesture {
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                session.touching = event.changes.any { it.pressed }
                            } while (session.touching)
                        }
                    } finally {
                        session.touching = false
                    }
                },
            verticalArrangement = Arrangement.SpaceEvenly,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            @Composable
            fun Grip(edge: String) {
                PanelGrip("Move remote from $edge", REMOTE_DP_PER_METRE, Modifier.fillMaxWidth().height(44.dp)) {
                    if (it != Offset.Zero) session.parked = true
                    session.gripOffset = it
                }
            }
            Grip("top")
            if (session.formats) {
                for (pair in FilmMode.entries.chunked(2)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (choice in pair) {
                            Key(
                                choice.label,
                                Modifier.weight(1f),
                                session.film.mode == choice,
                            ) { session.film.choose(choice) }
                        }
                    }
                }
                Key("Playback", Modifier.fillMaxWidth(), true) { session.formats = false }
            } else if (session.roomControl) {
                RoomControls(session)
            } else if (setup && session.space != Space.Home) {
                SeatControls(session)
            } else if (setup) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Key("Free", Modifier.weight(1f), session.mode == Placement.Free) { session.mode = Placement.Free }
                    Key("Pin to wall", Modifier.weight(1f), session.mode == Placement.Wall, pin)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Key("Follow view", Modifier.weight(1f), session.mode == Placement.Follow) {
                        session.mode =
                            Placement.Follow
                    }
                    Key("Recenter", Modifier.weight(1f)) {
                        session.mode = Placement.Free
                        session.center = true
                        session.parked = false
                        session.error = null
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Key("Room", Modifier.width(62.dp)) { session.light = 100 }
                    Track("Immersion", 1 - session.light / 100f, true, Modifier.weight(1f)) {
                        session.light = 100 - (it * 100).toInt()
                    }
                    Key("Cinema", Modifier.width(72.dp)) { session.light = 0 }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label("Screen")
                    Track("Screen size", session.size - 0.5f, true, Modifier.weight(1f)) { session.size = 0.5f + it }
                    Label("${(session.size * 100).toInt()}%")
                }
            } else {
                val playing = control?.playing == true
                RemoteKey(
                    if (playing) PlayerIcons.Pause else PlayerIcons.Play,
                    if (playing) "Pause" else "Play",
                    true,
                ) {
                    control?.toggle?.invoke()
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val back = control?.skipBackMs ?: 10_000
                    val forward = control?.skipForwardMs ?: 10_000
                    Key("−${back / 1000} s", Modifier.weight(1f), true) { control?.skip(-back) }
                    Key("+${forward / 1000} s", Modifier.weight(1f), true) { control?.skip(forward) }
                }
                Column {
                    Track(
                        "Seek",
                        if (duration > 0) position.toFloat() / duration else 0f,
                        false,
                        Modifier.fillMaxWidth(),
                        control,
                    ) {
                        if (duration > 0) control?.seek?.invoke((duration * it).toLong())
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Label(time(position))
                        Label(time(duration.coerceAtLeast(0)))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    RemoteKey(PlayerIcons.Subtitles, "Subtitles") { control?.subtitles?.invoke() }
                    RemoteKey(PlayerIcons.Audio, "Audio tracks") { control?.audio?.invoke() }
                    RemoteKey(PlayerIcons.Chapters, "Chapters") { control?.chapters?.invoke() }
                    RemoteKey(PlayerIcons.Settings, "Playback options") { control?.options?.invoke() }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    RemoteKey(PlayerIcons.Home, "Room controls") { session.roomControl = true }
                    RemoteKey(
                        PlayerIcons.Appearance,
                        if (session.blackout) "Restore lights" else "Lights out",
                        lit = session.blackout,
                    ) { session.blackout = !session.blackout }
                    val placement = if (session.space == Space.Home) "Screen placement" else "Seat"
                    RemoteKey(PlayerIcons.More, placement) { setup = true }
                    RemoteKey(PlayerIcons.ClosePlayer, "Close video", action = close)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val stereo = if (session.film.mode == FilmMode.Auto) control?.stereo else session.film.mode.layout
                    Key("3D", Modifier.width(58.dp), stereo != null) { session.formats = true }
                    Key(if (session.browsing) "Video" else "Browse", Modifier.weight(1f)) {
                        session.browsing = !session.browsing
                    }
                    val centered = !session.parked && session.dock == Dock.Centre
                    Key(if (centered) "Dock" else "Closer", Modifier.weight(1f)) {
                        session.dock = if (centered) Dock.Right else Dock.Centre
                        session.parked = false
                    }
                }
            }
            if (setup && session.space != Space.Home) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (session.firstSeat) {
                        Key("Skip", Modifier.weight(1f)) {
                            session.seat = Seat()
                            session.saveSeat()
                        }
                    }
                    Key("Save seat", Modifier.weight(1f), true, session::saveSeat)
                }
            } else if (setup || session.roomControl) {
                session.error?.let { Label(it) }
                Key("Playback", Modifier.fillMaxWidth(), true) {
                    setup = false
                    session.roomControl = false
                }
            }
            Grip("bottom")
        }
    }
}

@Composable
private fun RemoteKey(
    icon: ImageVector,
    label: String,
    primary: Boolean = false,
    lit: Boolean = false,
    action: () -> Unit,
) {
    val bright = primary || lit
    Box(
        Modifier
            .size(if (primary) 100.dp else 58.dp)
            .clip(RoundedCornerShape(if (primary) 50.dp else 20.dp))
            .background(if (bright) Color(0xffdceaff) else Color(0xff111318))
            .clickable(onClick = action),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            icon,
            label,
            Modifier.size(if (primary) 52.dp else 28.dp),
            colorFilter = ColorFilter.tint(if (bright) Color(0xff182334) else Color.White),
        )
    }
}

@Composable
private fun Docks(session: CinemaSession) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (dock in Dock.entries) {
            Key(dock.label, Modifier.weight(1f), !session.parked && session.dock == dock) {
                session.dock = dock
                session.parked = false
            }
        }
    }
}

@Composable
private fun SeatControls(session: CinemaSession) {
    val seat = session.seat
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Key("Upright", Modifier.weight(1f), seat.upright) { session.seat = seat.copy(upright = true) }
            Key("Reclined", Modifier.weight(1f), !seat.upright) { session.seat = seat.copy(upright = false) }
        }
        SeatAdjustment("Height", seat.heightCm) { session.seat = session.seat.copy(heightCm = it) }
        SeatAdjustment("Forward", seat.forwardCm) { session.seat = session.seat.copy(forwardCm = it) }
        Row {
            Key("Recenter room", Modifier.weight(1.5f)) { session.center = true }
            Key("Reset", Modifier.weight(1f)) { session.seat = Seat(upright = seat.upright) }
        }
        if (!session.firstSeat) Docks(session)
    }
}

@Composable
private fun SeatAdjustment(
    label: String,
    value: Int,
    change: (Int) -> Unit,
) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Label(label)
            Label("$value cm")
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Key("−", Modifier.width(48.dp)) { change((value - 1).coerceAtLeast(-SEAT_LIMIT_CM)) }
            val span = SEAT_LIMIT_CM * 2f
            Track(label, (value + SEAT_LIMIT_CM) / span, true, Modifier.weight(1f)) {
                change((it * span + 0.5f).toInt() - SEAT_LIMIT_CM)
            }
            Key("+", Modifier.width(48.dp)) { change((value + 1).coerceAtMost(SEAT_LIMIT_CM)) }
        }
    }
}

@Composable
private fun RoomControls(session: CinemaSession) {
    val reality = session.reality
    Column {
        for (pair in Space.entries.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (space in pair) {
                    Key(
                        space.label,
                        Modifier.weight(1f).height(50.dp),
                        session.space == space,
                    ) { session.space = space }
                }
            }
        }
        if (session.space != Space.Home) {
            Row(Modifier.height(50.dp), verticalAlignment = Alignment.CenterVertically) {
                Label("Reality")
                if (reality.access) {
                    Track("Reality", reality.level / 100f, true, Modifier.weight(1f)) {
                        reality.select((it * 100).toInt())
                    }
                    Label("${reality.level}%")
                } else {
                    Key("Allow room access", Modifier.weight(1f), action = reality.requestAccess)
                }
            }
            Row(Modifier.height(50.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Key("Off", Modifier.weight(1f), reality.level == 0) { reality.select(0) }
                if (reality.access) {
                    Key("In reach", Modifier.weight(1f), reality.level == 50) { reality.select(50) }
                }
                Key("Full", Modifier.weight(1f), reality.level == 100) { reality.select(100) }
            }
        }
        val full = session.space != Space.Home && reality.level == 100
        Box {
            RoomLighting(session, if (full) Modifier.alpha(0.38f).clearAndSetSemantics {} else Modifier)
            if (full) {
                Box(
                    Modifier.matchParentSize().pointerInput(Unit) {
                        awaitPointerEventScope { while (true) awaitPointerEvent() }
                    },
                )
            }
        }
    }
}

@Composable
private fun RoomLighting(
    session: CinemaSession,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        if (session.space != Space.Home) {
            Row(Modifier.height(50.dp), verticalAlignment = Alignment.CenterVertically) {
                val level = session.houseTarget
                Key(if (session.autoDim) "Auto dim" else "Manual", Modifier.width(84.dp), session.autoDim) {
                    session.autoDim = !session.autoDim
                }
                Track("House lights", level, true, Modifier.weight(1.4f)) {
                    session.autoDim = false
                    session.house = it
                    session.blackout = false
                }
                Label("${(level * 100).toInt()}%")
            }
        }
        Row(Modifier.height(50.dp), verticalAlignment = Alignment.CenterVertically) {
            Label("Screen glow")
            Track("Screen glow", if (session.blackout) 0f else session.glow, true, Modifier.weight(1f)) {
                session.glow = it
                session.blackout = false
            }
        }
        Row(Modifier.height(50.dp), verticalAlignment = Alignment.CenterVertically) {
            when (session.space) {
                Space.Home -> {}

                Space.Cinema, Space.Linus, Space.Gold, Space.Imax -> {
                    val lit = session.aisle && !session.blackout
                    Key(if (lit) "Aisle on" else "Aisle off", Modifier.weight(1f), lit) {
                        session.aisle = !lit
                        session.blackout = false
                    }
                }

                Space.Lounge -> {
                    Label("Fireplace")
                    Track("Fireplace", if (session.blackout) 0f else session.fire, true, Modifier.weight(1f)) {
                        session.fire = it
                        session.blackout = false
                    }
                }
            }
        }
    }
}

@Composable
private fun Key(
    text: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    action: () -> Unit,
) {
    Button(
        onClick = action,
        modifier = modifier.height(62.dp),
        style = if (active) ButtonStyle.Secondary else ButtonStyle.Borderless,
        shape = RoundedCornerShape(22.dp),
        expanded = true,
        contentPadding = PaddingValues(0.dp),
    ) { Label(text) }
}

@Composable
private fun Label(text: String) {
    BasicText(text, style = TextStyle(color = Color.White, fontSize = 17.sp), maxLines = 1)
}

@Composable
private fun Track(
    label: String,
    fraction: Float,
    live: Boolean,
    modifier: Modifier = Modifier,
    control: PlaybackRemote.Controls? = null,
    change: (Float) -> Unit,
) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val update by rememberUpdatedState(change)
    Canvas(
        modifier
            .height(60.dp)
            .padding(horizontal = 16.dp)
            .semantics {
                contentDescription = label
                setProgress {
                    change(it.coerceIn(0f, 1f))
                    true
                }
            }.pointerInput(label, control) {
                try {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        var pointer = down
                        while (true) {
                            val value = (pointer.position.x / size.width).coerceIn(0f, 1f)
                            drag = value
                            if (live || !pointer.pressed) update(value)
                            if (!pointer.pressed) break
                            pointer =
                                awaitPointerEvent().changes.firstOrNull { it.id == down.id && !it.isConsumed } ?: break
                            pointer.consume()
                        }
                        drag = null
                    }
                } finally {
                    drag = null
                }
            },
    ) {
        val start = Offset(0f, center.y)
        val end = Offset(size.width * (drag ?: fraction.coerceIn(0f, 1f)), center.y)
        drawLine(Color.DarkGray, start, Offset(size.width, center.y), 7.dp.toPx(), StrokeCap.Round)
        drawLine(Color.White, start, end, 7.dp.toPx(), StrokeCap.Round)
        drawCircle(Color.White, 10.dp.toPx(), end)
    }
}

@Preview(widthDp = 288, heightDp = 600)
@Composable
private fun RemotePreview() {
    CinemaRemote(remember { CinemaSession() }, null, {}, {})
}

@Preview(widthDp = 288, heightDp = 600)
@Composable
private fun FormatsPreview() {
    CinemaRemote(remember { CinemaSession().apply { formats = true } }, null, {}, {})
}

@Preview(widthDp = 288, heightDp = 600)
@Composable
private fun TheatrePreview() {
    CinemaRemote(remember { CinemaSession().apply { space = Space.Linus } }, null, {}, {})
}

@Preview(widthDp = 288, heightDp = 600)
@Composable
private fun RoomPreview() {
    CinemaRemote(remember { CinemaSession().apply { setup = true } }, null, {}, {})
}

@Preview(widthDp = 288, heightDp = 600)
@Composable
private fun SeatPreview() {
    CinemaRemote(
        remember {
            CinemaSession().apply {
                space = Space.Linus
                setup = true
            }
        },
        null,
        {},
        {},
    )
}

@Preview(widthDp = 288, heightDp = 600)
@Composable
private fun ReclinedPreview() {
    CinemaRemote(
        remember {
            CinemaSession().apply {
                space = Space.Cinema
                setup = true
                firstSeat = false
                seat = Seat(upright = false, heightCm = -30, forwardCm = 30)
                dock = Dock.Left
            }
        },
        null,
        {},
        {},
    )
}

@Preview(widthDp = 288, heightDp = 600)
@Composable
private fun DockPreview() {
    CinemaRemote(
        remember {
            CinemaSession().apply {
                space = Space.Lounge
                parked = true
                blackout = true
            }
        },
        null,
        {},
        {},
    )
}

@Preview(widthDp = 288, heightDp = 600)
@Composable
private fun LightsPreview() = RoomPreview(Space.Cinema, 50)

@Preview(widthDp = 288, heightDp = 600)
@Composable
private fun AccessPreview() = RoomPreview(Space.Gold, null)

@Preview(widthDp = 288, heightDp = 600)
@Composable
private fun FullPreview() = RoomPreview(Space.Imax, 100)

@Preview(widthDp = 288, heightDp = 600)
@Composable
private fun HearthPreview() = RoomPreview(Space.Lounge, 0)

@Composable
private fun RoomPreview(
    room: Space,
    level: Int?,
) {
    CinemaRemote(
        remember {
            CinemaSession().apply {
                roomControl = true
                space = room
                reality.access = level != null
                reality.select(level ?: 0)
            }
        },
        null,
        {},
        {},
    )
}
