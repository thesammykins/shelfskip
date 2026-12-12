package com.sammykins.player.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.Layout
import com.sammykins.player.core.designsystem.LayoutSetting
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PanelTheme
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.ProfileSetting
import com.sammykins.player.model.EpisodeAutoplay
import com.sammykins.player.model.MarkerSkip
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Resolution
import com.sammykins.player.playback.LanguageDefaults
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.SubtitleMode

private const val TV = "id:tv_1080p"

private class ProfileProvider : PreviewParameterProvider<DisplayProfile> {
    override val values = DisplayProfile.entries.asSequence()
}

@Composable
private fun Preview(
    profile: DisplayProfile,
    state: SettingsState,
    layout: Layout = Layout.Backdrop,
    input: Input = Input.Remote,
) {
    PlayerTheme(profile = profile, layout = layout, input = input) {
        SettingsScreen(
            state = state,
            destinations =
                listOf(
                    NavDestination("Downloads", PlayerIcons.Download),
                    NavDestination("Settings", PlayerIcons.Settings),
                ),
            selected = 1,
            onSelect = {},
            onTheme = {},
            onLayout = {},
            onProfile = {},
            onPlayback = {},
            onQuality = {},
            onDownloadQuality = {},
            userName = "Alex",
            askAtLaunch = input == Input.Touch,
            onAskAtLaunch = {},
            onSwitchUser = {},
        )
    }
}

/** The defaults. Automatic only ever detects glasses or a TV; a projector is picked by hand. */
@Preview(device = TV)
@Composable
private fun DefaultsPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) {
    Preview(
        profile,
        SettingsState.Ready(
            Settings(),
            detected =
                if (profile ==
                    DisplayProfile.Glasses
                ) {
                    profile
                } else {
                    DisplayProfile.Tv
                },
        ),
    )
}

/** Glass on, Tonal rail picked by name, the display pinned to Projector and passthrough off. */
@Preview(device = TV)
@Composable
private fun ChangedPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) {
    Preview(
        profile,
        SettingsState.Ready(
            Settings(
                PanelTheme.Glass,
                LayoutSetting.TonalRail,
                ProfileSetting.Projector,
                PlaybackOutput(audioPassthrough = false),
            ),
            detected = DisplayProfile.Tv,
        ),
    )
}

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun FloatingSettingsPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = Preview(
    profile,
    SettingsState.Ready(Settings(layout = LayoutSetting.Floating), profile),
    Layout.Floating,
)

@Preview(device = TV)
@Composable
private fun LoadingPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) {
    Preview(profile, SettingsState.Loading)
}

@Preview(widthDp = 560, heightDp = 540)
@Composable
private fun QualityPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = PlayerTheme(profile) {
    PlayerBackground {
        Box(Modifier.padding(16.dp)) {
            androidx.compose.foundation.layout.Column {
                QualitySection(PlaybackQuality(Resolution.HD, Resolution.FULL_HD), {})
            }
        }
    }
}

@Preview(widthDp = 560, heightDp = 460)
@Composable
private fun LanguagesPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = PlayerTheme(profile) {
    PlayerBackground {
        androidx.compose.foundation.layout.Column(
            Modifier.padding(16.dp),
            verticalArrangement =
                androidx.compose.foundation.layout.Arrangement
                    .spacedBy(12.dp),
        ) {
            LanguageSection(LanguageDefaults("ja", "en", SubtitleMode.Foreign)) {}
            SubtitleDefaults(PlaybackOutput(), {})
        }
    }
}

@Preview(widthDp = 560, heightDp = 380)
@Composable
private fun UpdatesPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = PlayerTheme(profile) {
    PlayerBackground {
        androidx.compose.foundation.layout.Column(Modifier.padding(16.dp)) {
            listOf(
                UpdateState.Idle.label,
                UpdateState.Checking.label,
                "Download build 42",
                UpdateState.Downloading.label,
                "Install update",
                UpdateState.Current.label,
                UpdateState.Failed.label,
            ).forEach {
                UpdateRow(it, {})
            }
        }
    }
}

@Preview(widthDp = 560, heightDp = 240)
@Composable
private fun PlaybackCuePreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = PlayerTheme(profile) {
    PlayerBackground {
        androidx.compose.foundation.layout.Column(Modifier.padding(16.dp)) {
            PlaybackCueRows(PlaybackCues(), {}, {}, {})
        }
    }
}

@Preview(widthDp = 360, heightDp = 300)
@Composable
private fun PhonePlaybackCuePreview() =
    PlayerTheme(DisplayProfile.Tv, input = Input.Touch) {
        PlayerBackground {
            androidx.compose.foundation.layout.Column(Modifier.padding(16.dp)) {
                PlaybackCueRows(PlaybackCues(EpisodeAutoplay.Off, MarkerSkip.Automatic, MarkerSkip.Hidden), {}, {}, {})
            }
        }
    }

@Preview(device = "id:pixel_9")
@Preview(widthDp = 344, heightDp = 760)
@Preview(widthDp = 840, heightDp = 720)
@Preview(widthDp = 1280, heightDp = 800)
@Composable
private fun TouchPreview() =
    Preview(DisplayProfile.Tv, SettingsState.Ready(Settings(), detected = DisplayProfile.Tv), input = Input.Touch)
