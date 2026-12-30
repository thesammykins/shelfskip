package com.sammykins.player.feature.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.Layout
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerShell
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PreviewScene
import com.sammykins.player.core.designsystem.SceneProvider
import com.sammykins.player.model.Booking
import com.sammykins.player.model.LiveChannel
import com.sammykins.player.model.Programme
import com.sammykins.player.model.RecordingRule
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

private val start = LocalDateTime.of(2026, 1, 5, 19, 0).atZone(ZoneId.systemDefault()).toInstant()
private val stations =
    listOf("71" to "Coral", "82" to "Lagoon", "83" to "Range", "90" to "Metro", "94" to "Quarry", "101" to "Pebble")
        .mapIndexed { i, (number, name) -> Station(LiveChannel(i, number, name), { emptyList() }) { error("Preview") } }

/** Titles with the minutes each lasts, from when the first began. Quarry has no listings. */
private val evening =
    listOf(
        -30 to listOf("Estuary" to 60, "Island Birds" to 30, "The Salt Path Home" to 95, "Late Tide" to 60),
        0 to
            listOf(
                "Evening News" to 20,
                "Weather" to 5,
                "Sport Round-up" to 10,
                "Business Brief" to 10,
                "Local Stories" to 15,
                "The Harbour Files" to 60,
            ),
        -50 to listOf("The Coast Road" to 140, "Outside the City" to 60),
        -15 to listOf("Cup Final" to 135, "Match Report" to 30),
        0 to emptyList(),
        0 to
            listOf(
                "Tiny Robots" to 15,
                "Moss & Pip" to 10,
                "Cloud School" to 10,
                "Paper Zoo" to 25,
                "Bedtime Atlas" to 20,
            ),
    )

private fun shows(station: Int): List<Programme<Int>> {
    val (first, titles) = evening[station]
    var at = start.plusSeconds(first * 60L)
    return titles.mapIndexed { i, (title, minutes) ->
        Programme(station, "$i", title, at, at.plusSeconds(minutes * 60L)).also { at = it.end }
    }
}

@Composable
private fun ExampleGuide(
    profile: DisplayProfile,
    input: Input,
    short: Boolean = false,
    layout: Layout = Layout.Backdrop,
) {
    var home by remember { mutableStateOf(setOf("71")) }
    PlayerTheme(profile = profile, layout = layout, input = input) {
        Framed(frame) {
            val now = start.plusSeconds(720)
            val place =
                remember {
                    GuidePlace(now).apply {
                        val news = shows(1).blocks(now, now)
                        if (short) open(1, news[2], now)
                    }
                }
            TvGuide(
                stations,
                now,
                place,
                emptyList(),
                { station -> shows(stations.indexOf(station)) },
                { _, _ -> },
                { _, _ -> },
                {},
                { it.number in home },
                { home = home + it.number },
            )
        }
    }
}

private val frame =
    LiveTvFrame(
        listOf(
            NavDestination("Home", PlayerIcons.Home),
            NavDestination("Library", PlayerIcons.Library),
            NavDestination("Search", PlayerIcons.Search),
            NavDestination("Live TV", PlayerIcons.LiveTv, pinned = true),
            NavDestination("Settings", PlayerIcons.Settings),
        ),
        3,
        {},
        null,
        { false },
        {},
    )

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Guide(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = ExampleGuide(scene.profile, Input.Remote, layout = scene.layout)

@Preview(widthDp = 360, heightDp = 720)
@Preview(widthDp = 640, heightDp = 360, fontScale = 1.5f)
@Composable
private fun Phone() = ExampleGuide(DisplayProfile.Tv, Input.Touch, short = true)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun ShortProgramme() = ExampleGuide(DisplayProfile.Tv, Input.Remote, short = true)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Loading() = PlayerTheme { WaitForTv() }

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun NoChannels() = PlayerTheme { Framed(frame) { NoChannelList() } }

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun Unavailable() =
    PlayerTheme(input = Input.Touch) {
        Framed(frame) { NoGuide {} }
    }

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Recordings() = PlayerTheme { SavedRecordings(emptyList(), emptyList(), { null }, { false }, {}, {}, {}) }

private class Scheduled(
    override val title: String,
    override val rule: RecordingRule = RecordingRule.Once,
    override val start: Instant? = null,
    override val refused: Boolean = false,
) : Booking {
    override fun covers(programme: Programme<*>) = false
}

/** Plex keeps finished recordings in the library. */
@Preview(widthDp = 960, heightDp = 540)
@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PlexRecordings() =
    PlayerTheme {
        val bookings =
            listOf(
                Scheduled("Night Trains", RecordingRule.Series),
                Scheduled("Night Trains · The Long Tunnel", start = start),
                Scheduled("Estuary", start = start, refused = true),
            )
        SavedRecordings(bookings, null, { if (it.refused) "Den" else "Lounge" }, { false }, {}, {}, {})
    }

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun NoTuner() =
    PlayerTheme(input = Input.Touch) {
        val show = Programme("71", "1", "Estuary", start, start.plusSeconds(3600))
        RecordingQuestion(Question.NoTuner(show), null, {}, {}, { _, _, _ -> }, {}, {}, {})
    }

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun Conflict() =
    PlayerTheme(input = Input.Touch) {
        TvMessage(
            "Which recording should stay?",
            "Estuary overlaps Night Trains.",
            {},
            listOf(
                ButtonAction("Keep Night Trains", {}, primary = true),
                ButtonAction("Record Estuary instead", {}),
            ),
        )
    }

@Composable
private fun ExamplePlayer(
    scene: PreviewScene,
    input: Input,
) {
    PlayerTheme(scene.profile, scene.layout, input = input) {
        PlayerShell(
            true,
            video = {
                val backdrop = Brush.verticalGradient(listOf(Color(0xFF315869), Color(0xFF121E32)))
                Box(Modifier.fillMaxSize().background(backdrop))
            },
            dock = { LiveDock("Estuary", "71 Coral", LiveClock(false, 75_000, 0, 380_000), {}, {}) },
            onTouchClose = {},
            overlay = { LiveActions(ButtonAction("Record", {}), {}) },
        )
    }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Watching(
    @PreviewParameter(SceneProvider::class) scene: PreviewScene,
) = ExamplePlayer(scene, Input.Remote)

@Preview(widthDp = 360, heightDp = 720)
@Preview(widthDp = 640, heightDp = 360, fontScale = 1.5f)
@Composable
private fun WatchingPhone() = ExamplePlayer(PreviewScene(DisplayProfile.Tv, Layout.Backdrop), Input.Touch)
