package com.sammykins.player.feature.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.ProfileProvider
import com.sammykins.player.plex.HomeUser

@Composable
private fun OnboardingPreview(
    state: OnboardingState,
    profile: DisplayProfile = DisplayProfile.Tv,
    input: Input = Input.Remote,
) {
    PlayerTheme(profile = profile, input = input) {
        OnboardingScreen(state, onPick = {}, onRetry = {}, onSignInAgain = {}, onDownloads = {})
    }
}

private val linking = OnboardingState.Linking("K7QM", "https://plex.tv/link/?pin=K7QM")

private val members =
    listOf("Alex", "Charlie", "Sam", "Jamie", "Robin", "Guest").mapIndexed { i, name ->
        HomeUser(
            "user$i",
            name,
            i == 0,
            i < 2,
        )
    }

@Preview(device = "id:tv_1080p")
@Composable
private fun UsersPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = OnboardingPreview(OnboardingState.Users(members, false), profile)

@Preview(device = "id:tv_1080p")
@Composable
private fun PinPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = OnboardingPreview(OnboardingState.Pin(members.first(), 2), profile)

@Preview(device = "id:tv_1080p")
@Composable
private fun PinCheckingPreview() = OnboardingPreview(OnboardingState.Pin(members.first(), 4))

@Preview(device = "id:tv_1080p")
@Composable
private fun PinRetryPreview() = OnboardingPreview(OnboardingState.Pin(members.first(), wrong = true))

@Preview(device = "id:pixel_9")
@Composable
private fun UsersPhonePreview() = OnboardingPreview(OnboardingState.Users(members, false), input = Input.Touch)

@Preview(device = "id:pixel_9")
@Composable
private fun PinPhonePreview() =
    OnboardingPreview(OnboardingState.Pin(members.first(), wrong = true), input = Input.Touch)

@Preview(device = "id:tv_1080p")
@Composable
private fun OfflineUsersPreview() = OnboardingPreview(OnboardingState.Users(members, true))

@Preview(device = "id:tv_1080p")
@Composable
private fun NoAccessPreview() = OnboardingPreview(OnboardingState.NoAccess)

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingLinkingTvPreview() = OnboardingPreview(linking)

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingLinkingProjectorPreview() = OnboardingPreview(linking, DisplayProfile.Projector)

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingLinkingGlassesPreview() = OnboardingPreview(linking, DisplayProfile.Glasses)

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingServersPreview() =
    OnboardingPreview(
        OnboardingState.ChoosingServer(listOf(ServerOption("a", "Living room"), ServerOption("b", "Studio"))),
    )

@Preview(widthDp = 640, heightDp = 360, fontScale = 1.4f)
@Composable
private fun ServerListPreview() =
    OnboardingPreview(
        OnboardingState.ChoosingServer(List(12) { ServerOption("$it", "Studio ${it + 1}") }),
        input = Input.Touch,
    )

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingStartingPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = OnboardingPreview(OnboardingState.Starting, profile)

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingConnectingPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = OnboardingPreview(OnboardingState.Connecting("Living room"), profile)

@Preview(device = "id:pixel_9")
@Composable
private fun StartingPhonePreview() = OnboardingPreview(OnboardingState.Starting, input = Input.Touch)

@Preview(widthDp = 360, heightDp = 740, fontScale = 2f)
@Composable
private fun ConnectingPhonePreview() = OnboardingPreview(OnboardingState.Connecting("Living room"), input = Input.Touch)

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingNoServersPreview() = OnboardingPreview(OnboardingState.NoServers)

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingUnreachablePreview() = OnboardingPreview(OnboardingState.Unreachable("Living room"))

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingUnreachableProjectorPreview() =
    OnboardingPreview(OnboardingState.Unreachable("Living room"), DisplayProfile.Projector)

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingUnreachableGlassesPreview() =
    OnboardingPreview(OnboardingState.Unreachable("Living room"), DisplayProfile.Glasses)

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingUnreachableFirstServerPreview() = OnboardingPreview(OnboardingState.Unreachable(null))

private val serversOff = OnboardingState.Unreachable("Living room", serversOff = true)

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingServersOffPreview() = OnboardingPreview(serversOff)

@Preview(widthDp = 360, heightDp = 640)
@Preview(widthDp = 320, heightDp = 480, fontScale = 1.6f)
@Composable
private fun OnboardingServersOffPhonePreview() = OnboardingPreview(serversOff, input = Input.Touch)

private val relink = OnboardingState.SignInRequired(canOpenDownloads = true)

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingSignInRequiredPreview() = OnboardingPreview(relink)

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingSignInRequiredProjectorPreview() = OnboardingPreview(relink, DisplayProfile.Projector)

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingSignInRequiredGlassesPreview() = OnboardingPreview(relink, DisplayProfile.Glasses)

@Preview(device = "id:tv_1080p")
@Composable
private fun OnboardingSignInRequiredWithoutDownloadsPreview() =
    OnboardingPreview(OnboardingState.SignInRequired(canOpenDownloads = false))

@Preview(device = "id:pixel_9")
@Composable
private fun OnboardingUnreachablePhonePreview() =
    OnboardingPreview(OnboardingState.Unreachable("Living room"), input = Input.Touch)

@Preview(device = "id:pixel_9")
@Composable
private fun OnboardingSignInRequiredPhonePreview() = OnboardingPreview(relink, input = Input.Touch)

@Preview(device = "id:pixel_9")
@Composable
private fun OnboardingLinkingPhonePreview() = OnboardingPreview(linking, input = Input.Touch)

@Preview(device = "id:pixel_9")
@Composable
private fun OnboardingServersPhonePreview() =
    OnboardingPreview(
        OnboardingState.ChoosingServer(listOf(ServerOption("a", "Living room"), ServerOption("b", "Studio"))),
        input = Input.Touch,
    )
