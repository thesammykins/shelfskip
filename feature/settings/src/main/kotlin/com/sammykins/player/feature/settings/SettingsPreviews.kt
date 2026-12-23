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
import com.sammykins.player.core.designsystem.DialogPreview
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
import com.sammykins.player.diagnostics.ReportSession
import com.sammykins.player.model.ConversionPermission
import com.sammykins.player.model.EpisodeAutoplay
import com.sammykins.player.model.MarkerSkip
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Resolution
import com.sammykins.player.model.StreamConversion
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
            onConversion = { _, _ -> },
            onDownloadQuality = {},
            userName = "Alex",
            askAtLaunch = input == Input.Touch,
            onAskAtLaunch = {},
            onSwitchUser = {},
            onParty = {},
            onAirPlay = {},
            artworkBytes = 116_000_000,
            onPlayWithScreenOff = if (input == Input.Touch) ({}) else null,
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

/** Glass on, Tonal rail picked by name, the display pinned to Projector, passthrough off and AirPlay on. */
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
                airPlay = true,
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
                StreamConversion(ConversionPermission.On, ConversionPermission.Off),
                { _, _ -> },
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
            val release = Release(401, "", "")
            listOf(
                UpdateState.Idle,
                UpdateState.Checking,
                UpdateState.Downloading(release),
                UpdateState.Ready(release, android.content.Intent()),
                UpdateState.Current(401, 401),
                UpdateState.Failed(UpdateProblem.Offline),
                UpdateState.Incompatible,
            ).forEach {
                UpdateSection(it, {}, {})
            }
        }
    }
}

/** Build 401's notes as the updater reads them, links included. */
private const val NOTES_WITH_LINKS =
    "- Controls in Watch Together and self-hosted parties stay up while you use them and follow Android’s " +
        "Time to take action setting.\n\n" +
        "This adds to [0.1.395](https://github.com/thesammykins/shelfskip/releases/tag/build-395), which brought " +
        "Live TV, several Plex servers together and Direct Stream.\n\n" +
        "See the [changelog](https://github.com/thesammykins/shelfskip/blob/build-401/CHANGELOG.md) for every change."

@Preview(widthDp = 560, heightDp = 1700)
@Composable
private fun UpdateMessagesPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = PlayerTheme(profile) {
    PlayerBackground {
        Column(Modifier.padding(16.dp)) {
            val release = Release(402, "", "")
            listOf(
                UpdateState.Current(401, 401),
                UpdateState.Current(420, 401),
                UpdateState.Downloading(release, 42),
                UpdateState.Failed(UpdateProblem.Offline),
                UpdateState.Failed(UpdateProblem.Offline, release),
                UpdateState.Failed(UpdateProblem.Limited(1_798_061_580_000)),
                UpdateState.Failed(UpdateProblem.Publishing(402)),
                UpdateState.Failed(UpdateProblem.Mismatch, release),
                UpdateState.Failed(UpdateProblem.NoInstaller, release),
                UpdateState.Failed(UpdateProblem.Unexpected("HTTP 502")),
            ).forEach {
                Column { UpdateSection(it, {}, {}) }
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
            UpdateSection(UpdateState.Available(Release(401, "", NOTES_WITH_LINKS)), {}, {})
        }
    }
}

@Preview(widthDp = 560, heightDp = 360)
@Composable
private fun RemoteReleasePreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = PlayerTheme(profile) {
    PlayerBackground {
        Column(Modifier.padding(16.dp)) {
            UpdateSection(UpdateState.Available(Release(401, "", NOTES_WITH_LINKS)), {}, {})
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

@Preview(widthDp = 960, heightDp = 1000)
@Composable
private fun ScreenOffPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = Preview(profile, SettingsState.Ready(Settings(playWithScreenOff = true), detected = profile), input = Input.Touch)

@Preview(widthDp = 360, heightDp = 600, fontScale = 1.6f)
@Composable
private fun PhoneDetailPreview() =
    PlayerTheme(DisplayProfile.Tv, input = Input.Touch) {
        PlayerBackground {
            SettingsPanes(remember { FocusRequester() }, remember { FocusRequester() }, true, {}) {
                PlaybackSection(
                    PlaybackOutput(),
                    {},
                    PlaybackQuality(),
                    {},
                    LanguageDefaults(),
                    {},
                    StreamConversion(),
                    { _, _ -> },
                )
            }
        }
    }

private val exampleReport =
    """
    Shelfskip diagnostic report
    App: 0.1.268 (build 268)
    Device: Example TV 4K, TV
    Android: 14 (API 34), arm64-v8a
    Display: 3840x2160 at 60 Hz
    Events: 3, newest first, times in UTC

    2026-12-19 03:10:02  playback failed  source=Stream  error=ERROR_CODE_IO_BAD_HTTP_STATUS  http=500  recovery=None  container=video/x-matroska  video=video/hevc  width=3840  height=2160  fps=24  range=Hdr10  audio=audio/eac3  channels=6  decoder=c2.example.hevc.decoder  passthrough=yes
    2026-12-19 03:09:38  playback opened  provider=Plex
    2026-12-19 02:48:03  app started
    """.trimIndent()

private val emptyReport = exampleReport.lineSequence().take(5).joinToString("\n") + "\nEvents: none recorded"

@Composable
private fun ReportExample(
    profile: DisplayProfile,
    state: ReportState,
    input: Input = Input.Remote,
) = PlayerTheme(profile, input = input) {
    PlayerBackground {
        Column(Modifier.padding(16.dp)) { ReportSection(state, {}) }
    }
}

@Preview(widthDp = 700, heightDp = 460)
@Composable
private fun ReportPreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = ReportExample(profile, ReportState.Ready(exampleReport, hasEvents = true))

@Preview(widthDp = 700, heightDp = 460)
@Composable
private fun ReportSavedPreview() =
    ReportExample(DisplayProfile.Tv, ReportState.Ready(emptyReport, hasEvents = false, note = ReportSession.Note.Saved))

@Preview(widthDp = 360, heightDp = 640)
@Composable
private fun PhoneReportPreview() =
    ReportExample(
        DisplayProfile.Tv,
        ReportState.Ready(exampleReport, hasEvents = true, note = ReportSession.Note.Copied),
        Input.Touch,
    )

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun ReportCodePreview(
    @PreviewParameter(ProfileProvider::class) profile: DisplayProfile,
) = DialogPreview(profile = profile) {
    PhoneCode("http://192.0.2.10:40000/0123456789abcdef0123456789abcdef")
}
