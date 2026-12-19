package com.sammykins.player.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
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
import com.sammykins.player.core.designsystem.PosterBackground
import com.sammykins.player.core.designsystem.PreferenceRow
import com.sammykins.player.core.designsystem.ProfileSetting
import com.sammykins.player.model.EpisodeAutoplay
import com.sammykins.player.model.MarkerSkip
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Resolution
import com.sammykins.player.playback.LanguageDefaults
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.SubtitleMode
import com.sammykins.player.playback.SubtitleStyle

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
        val tabs =
            buildList {
                add(NavDestination("Home", PlayerIcons.Home))
                add(NavDestination("Library", PlayerIcons.Library))
                add(NavDestination("Search", PlayerIcons.Search))
                add(NavDestination("Downloads", PlayerIcons.Download))
                if ((state as? SettingsState.Ready)?.settings?.parties == true) {
                    add(NavDestination("Watchlist", PlayerIcons.Bookmark))
                    add(NavDestination("Party · 4", PlayerIcons.Party))
                }
                add(NavDestination("Settings", PlayerIcons.Settings))
            }
        SettingsScreen(
            state = state,
            destinations = tabs,
            selected = tabs.lastIndex,
            onSelect = {},
            onTheme = {},
            onBackground = {},
            onLayout = {},
            onProfile = {},
            onPlayback = {},
            onQuality = {},
            onDownloadQuality = {},
            userName = "Alex",
            askAtLaunch = input == Input.Touch,
            onAskAtLaunch = {},
            onSwitchUser = {},
            onParty = {},
        )
    }
}

@Preview(device = TV)
@Composable
private fun PartiesPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) {
    Preview(profile, SettingsState.Ready(Settings(parties = true), detected = profile))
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
                theme = PanelTheme.Glass,
                background = PosterBackground.Frosted,
                layout = LayoutSetting.TonalRail,
                profile = ProfileSetting.Projector,
                playback = PlaybackOutput(audioPassthrough = false),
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
        Column(Modifier.padding(16.dp)) {
            PlaybackSection(
                PlaybackOutput(),
                {},
                PlaybackQuality(Resolution.HD, Resolution.FULL_HD),
                {},
                LanguageDefaults(),
                {},
            )
        }
    }
}

@Preview(widthDp = 560, heightDp = 560)
@Composable
private fun LanguagesPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = PlayerTheme(profile) {
    PlayerBackground {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement =
                androidx.compose.foundation.layout.Arrangement
                    .spacedBy(12.dp),
        ) {
            SubtitleSection(LanguageDefaults("ja", "en", SubtitleMode.Foreign), {}, PlaybackOutput(), {})
        }
    }
}

@Preview(widthDp = 580, heightDp = 460)
@Composable
private fun AppearancePreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = PlayerTheme(profile) {
    PlayerBackground {
        Column(Modifier.padding(16.dp)) {
            AppearanceSection(Settings(), profile, {}, {}, {}, {})
            PreferenceRow("Home shelves", "Edit", {})
        }
    }
}

@Preview(widthDp = 384, heightDp = 680)
@Composable
private fun FrostedPreview() =
    PlayerTheme(input = Input.Touch, background = PosterBackground.Frosted) {
        PlayerBackground {
            Column(Modifier.padding(16.dp)) {
                AppearanceSection(Settings(background = PosterBackground.Frosted), DisplayProfile.Tv, {}, {}, {}, {})
            }
        }
    }

@Preview(widthDp = 384, heightDp = 680)
@Composable
private fun SubtitleColourPreview() =
    PlayerTheme(input = Input.Touch) {
        val style =
            SubtitleStyle(SubtitleStyle.Size.Large, SubtitleStyle.Colour.Yellow, position = SubtitleStyle.Position.Top)
        PlayerBackground {
            Column(Modifier.padding(16.dp)) {
                SubtitleSection(LanguageDefaults(), {}, PlaybackOutput(subtitles = style), {})
            }
        }
    }

@Preview(widthDp = 560, heightDp = 480)
@Composable
private fun UpdatesPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = PlayerTheme(profile) {
    PlayerBackground {
        Column(Modifier.padding(16.dp)) {
            listOf(
                UpdateState.Idle,
                UpdateState.Checking,
                UpdateState.Downloading(""),
                UpdateState.Ready(android.content.Intent(), ""),
                UpdateState.Current,
                UpdateState.Failed,
                UpdateState.Incompatible,
            ).forEach {
                UpdateSection(it, {}, {})
            }
        }
    }
}

@Preview(widthDp = 360, heightDp = 380)
@Composable
private fun ReleasePreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = PlayerTheme(profile, input = Input.Touch) {
    PlayerBackground {
        Column(Modifier.padding(16.dp)) {
            val notes =
                "- On phones, Continue Watching follows your swipe. Resume and Details wait for the card to settle.\n" +
                    "- Playback stats now show the file, decoder and display separately, including any reported fallback."
            UpdateSection(UpdateState.Available(Release(208, "", notes)), {}, {})
        }
    }
}

@Preview(widthDp = 560, heightDp = 240)
@Composable
private fun PlaybackCuePreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = PlayerTheme(profile) {
    PlayerBackground {
        Column(Modifier.padding(16.dp)) {
            PlaybackCueRows(PlaybackCues(), {}, {}, {})
        }
    }
}

@Preview(widthDp = 360, heightDp = 300)
@Composable
private fun PhonePlaybackCuePreview() =
    PlayerTheme(DisplayProfile.Tv, input = Input.Touch) {
        PlayerBackground {
            Column(Modifier.padding(16.dp)) {
                PlaybackCueRows(PlaybackCues(EpisodeAutoplay.Off, MarkerSkip.Automatic, MarkerSkip.Hidden), {}, {}, {})
            }
        }
    }

@Preview(device = "id:pixel_9")
@Preview(widthDp = 780, heightDp = 680)
@Preview(widthDp = 360, heightDp = 640, fontScale = 1.6f)
@Composable
private fun PhonePreview() =
    Preview(DisplayProfile.Tv, SettingsState.Ready(Settings(), detected = DisplayProfile.Tv), input = Input.Touch)

@Preview(widthDp = 360, heightDp = 600, fontScale = 1.6f)
@Composable
private fun PhoneDetailPreview() =
    PlayerTheme(DisplayProfile.Tv, input = Input.Touch) {
        PlayerBackground {
            SettingsPanes(remember { FocusRequester() }, remember { FocusRequester() }, true, {}) {
                PlaybackSection(PlaybackOutput(), {}, PlaybackQuality(), {}, LanguageDefaults(), {})
            }
        }
    }
