package com.sammykins.player.feature.player

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.DialogPreview
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.Layout
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleKind
import com.sammykins.player.party.Connection
import com.sammykins.player.party.LocalOriginal
import com.sammykins.player.party.PartyItem
import com.sammykins.player.party.PauseRequest
import com.sammykins.player.party.Timeline
import com.sammykins.player.plex.PlexFriend

private val exampleItem = PartyItem("First snow", 2886000, series = "Northern Lights", season = 2, episode = 1)
private val exampleRoom =
    Connection.Joined(
        "EXAMPLEDEMQNLYMQCKFAKE23",
        Timeline(1, 1, exampleItem, 0, null, true, 3, 4, guests = listOf("Wren", "Moss", "Fern")),
        0,
    )
private val playing = exampleRoom.state.copy(position = 723_000, start = System.nanoTime() / 1_000_000, ready = 4)

private class HostRooms : PreviewParameterProvider<Timeline> {
    override val values =
        sequenceOf(
            exampleRoom.state,
            playing.copy(asking = "Wren"),
            playing.copy(start = null, requested = false, pausedFor = "Wren"),
        )
}

private class GuestRooms : PreviewParameterProvider<Timeline> {
    private val guest = playing.copy(guests = emptyList(), you = "Wren")
    override val values =
        sequenceOf(
            guest,
            guest.copy(request = PauseRequest.Pending),
            guest.copy(request = PauseRequest.Declined),
            guest.copy(start = null, requested = false),
        )
}

private class LobbyExamples : PreviewParameterProvider<PartyState> {
    private val title = Title("1", "Northern Lights", 0, 0, TitleKind.Show(2024))
    override val values =
        sequenceOf(
            PartyState.Entry(),
            PartyState.Lobby,
            PartyState.Pick("Choose your series", listOf(title, title.copy(kind = TitleKind.Show(1998))), title.name),
            PartyState.Busy("Checking your library…"),
            PartyState.Problem("Different cut or title") {},
            PartyState.Versions(
                listOf(1, 2).map {
                    LocalOriginal(
                        TitleDetails(title, emptyList()),
                        MediaPart("$it", "", null, emptyList(), durationMs = 2886000),
                    )
                },
            ),
            PartyState.Finished("Party full"),
        )
}

private class PartyDisplays : PreviewParameterProvider<Pair<DisplayProfile, Layout>> {
    override val values =
        DisplayProfile.entries.asSequence().flatMap { profile ->
            Layout.entries.map { profile to it }
        }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun TogetherPreview(
    @PreviewParameter(PartyDisplays::class) display: Pair<DisplayProfile, Layout>,
) {
    PlayerTheme(display.first, display.second) {
        PlayerBackground {
            TogetherControls(
                "First snow",
                "Rae, Mika, Noor",
                true,
                723000L,
                2886000L,
                {},
                {},
                {},
                ButtonAction("Leave", {}),
            )
        }
    }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun FriendsPreview() {
    val friends = listOf(PlexFriend(1, "Rae"), PlexFriend(2, "Mika"), PlexFriend(3, "Noor"))
    PlayerTheme { PlayerBackground { InviteFriends(TogetherPage.Invite("First snow", friends) {}, {}) } }
}

@Preview(widthDp = 320, heightDp = 640)
@Preview(widthDp = 390, heightDp = 844, fontScale = 2f)
@Composable
private fun FriendsPhone() {
    val friends = listOf(PlexFriend(1, "Rae Whitaker"), PlexFriend(2, "Mika Ainsworth-Patel (living room)"))
    PlayerTheme(input = Input.Touch) {
        PlayerBackground { InviteFriends(TogetherPage.Invite("First snow", friends) {}, {}) }
    }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun FriendsEmpty() {
    PlayerTheme { PlayerBackground { InviteFriends(TogetherPage.Invite("First snow", emptyList()) {}, {}) } }
}

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun TogetherHomePreview() {
    PlayerTheme(input = Input.Touch) { PlayerBackground { TogetherHome({}, {}, {}) } }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun TogetherLobbyPreview() {
    PlayerTheme {
        PlayerBackground {
            TogetherLobby(
                "First snow",
                "You · Rae · Mika · Noor",
                "3 of 4 ready",
                listOf(
                    ButtonAction("Start watching", {}, primary = true),
                    ButtonAction("Invite friends", {}),
                    ButtonAction("End party", {}),
                ),
            )
        }
    }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun PartyChoicePreview(
    @PreviewParameter(PartyDisplays::class) display: Pair<DisplayProfile, Layout>,
) {
    PlayerTheme(display.first, display.second) {
        PlayerBackground { PartyChoice(null, {}, {}) }
    }
}

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun PartyPreferencePreview() {
    PlayerTheme(input = Input.Touch) {
        PlayerBackground { PartyChoice(PartyMode.Plex, {}, {}) }
    }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun HostPreview(
    @PreviewParameter(PartyDisplays::class) display: Pair<DisplayProfile, Layout>,
) {
    PlayerTheme(display.first, display.second) {
        PlayerBackground { PartyControls(exampleRoom, true, {}, {}, {}, {}, {}, {}) }
    }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun HostRequestPreview(
    @PreviewParameter(HostRooms::class) state: Timeline,
) {
    PlayerTheme {
        PlayerBackground { PartyControls(exampleRoom.copy(state = state), true, {}, {}, {}, {}, {}, {}) }
    }
}

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun GuestPreview(
    @PreviewParameter(GuestRooms::class) state: Timeline,
) {
    PlayerTheme(input = Input.Touch) {
        PlayerBackground { PartyControls(exampleRoom.copy(state = state), false, {}, {}, {}, {}, {}, {}) }
    }
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun StartWithoutGuestPreview() {
    DialogPreview { ConfirmPlayback("3 of 4 ready · Waiting", {}, {}) }
}

@Preview(widthDp = 390, heightDp = 844)
@Composable
private fun LobbyPreview(
    @PreviewParameter(LobbyExamples::class) screen: PartyState,
) {
    PlayerTheme(input = Input.Touch) {
        PlayerBackground {
            ExampleLobby(screen)
        }
    }
}

@Composable
private fun ExampleLobby(screen: PartyState) {
    val room =
        when (screen) {
            is PartyState.Entry, is PartyState.Finished -> null
            PartyState.Lobby -> exampleRoom.copy(state = exampleRoom.state.copy(item = null))
            else -> exampleRoom
        }
    PartyLobby(
        screen,
        room,
        screen is PartyState.Lobby,
        "party.example.org",
        { _, _ -> },
        {},
        {},
        {},
        {},
        {},
        {},
        { _, _ -> },
        {},
    )
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun HostLobbyPreview(
    @PreviewParameter(PartyDisplays::class) display: Pair<DisplayProfile, Layout>,
) {
    PlayerTheme(display.first, display.second) {
        PlayerBackground { ExampleLobby(PartyState.Lobby) }
    }
}
