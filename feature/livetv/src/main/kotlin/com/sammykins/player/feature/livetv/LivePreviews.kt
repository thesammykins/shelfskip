package com.sammykins.player.feature.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.Layout
import com.sammykins.player.core.designsystem.PlayerShell
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.model.LiveChannel
import com.sammykins.player.model.Programme
import java.time.LocalDateTime
import java.time.ZoneId

private val start = LocalDateTime.of(2026, 1, 5, 19, 0).atZone(ZoneId.systemDefault()).toInstant()
private val stations =
    listOf("Coral", "Lagoon", "Range", "Metro").mapIndexed { i, name ->
        Station(LiveChannel(i, listOf("71", "82", "83", "90")[i], name), { emptyList() }) { error("Preview") }
    }
private val titles =
    listOf(
        "Estuary",
        "Island Birds",
        "Evening News",
        "Weather Watch",
        "The Coast Road",
        "Outside the City",
        "Cup Final",
        "Match Report",
    )

private class Profiles : PreviewParameterProvider<DisplayProfile> {
    override val values = DisplayProfile.entries.asSequence()
}

@Composable
private fun ExampleGuide(
    profile: DisplayProfile,
    input: Input,
    tomorrow: Boolean = false,
) {
    PlayerTheme(profile = profile, input = input) {
        TvGuide(stations, start.plusSeconds(720), tomorrow, emptyList(), 0, null, { station ->
            val index = stations.indexOf(station)
            List(2) { i ->
                val at = start.plusSeconds(i * 1800L + if (tomorrow) 86400L else 0L)
                Programme(index, "$i", titles[2 * index + i], at, at.plusSeconds(1800))
            }
        }, {}, { _, _ -> }, {}, {})
    }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Guide(
    @PreviewParameter(Profiles::class) profile: DisplayProfile,
) = ExampleGuide(profile, Input.Remote)

@Preview(widthDp = 360, heightDp = 720)
@Preview(widthDp = 640, heightDp = 360, fontScale = 1.5f)
@Composable
private fun Phone() = ExampleGuide(DisplayProfile.Tv, Input.Touch)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Tomorrow() = ExampleGuide(DisplayProfile.Tv, Input.Remote, tomorrow = true)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Loading() = PlayerTheme { WaitForTv() }

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun Unavailable() =
    PlayerTheme(input = Input.Touch) {
        TvMessage("Server unavailable", "Live TV", {}, listOf(ButtonAction("Try again", {})))
    }

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun Recordings() = PlayerTheme { SavedRecordings(emptyList(), emptyList(), { false }, {}, {}, {}) }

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

private class Scene(
    val profile: DisplayProfile,
    val layout: Layout,
)

private class Scenes : PreviewParameterProvider<Scene> {
    override val values =
        DisplayProfile.entries.asSequence().flatMap { profile ->
            Layout.entries.map { Scene(profile, it) }
        }
}

@Composable
private fun ExamplePlayer(
    scene: Scene,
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
    @PreviewParameter(Scenes::class) scene: Scene,
) = ExamplePlayer(scene, Input.Remote)

@Preview(widthDp = 360, heightDp = 720)
@Preview(widthDp = 640, heightDp = 360, fontScale = 1.5f)
@Composable
private fun WatchingPhone() = ExamplePlayer(Scene(DisplayProfile.Tv, Layout.Backdrop), Input.Touch)
