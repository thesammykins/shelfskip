package com.sammykins.player.feature.settings

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.ByInput
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.FilterChip
import com.sammykins.player.core.designsystem.Layout
import com.sammykins.player.core.designsystem.LayoutSetting
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.PanelTheme
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.ProfileSetting
import com.sammykins.player.core.designsystem.ScreenShell
import com.sammykins.player.core.designsystem.TopicTab
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.EpisodeAutoplay
import com.sammykins.player.model.MarkerSkip
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Resolution
import com.sammykins.player.playback.LanguageDefaults
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.PlaybackSpeed
import com.sammykins.player.playback.SubtitleStyle

/** What the Settings screen shows. */
@Immutable
sealed interface SettingsState {
    data object Loading : SettingsState

    /** [detected] is what Automatic finds on the attached display. */
    data class Ready(
        val settings: Settings,
        val detected: DisplayProfile,
    ) : SettingsState
}

/**
 * Theme, layout and display, each a row of chips with the current choice on. The Automatic chips
 * name what they resolve to on this display, so nothing needs explaining.
 */
@Composable
fun SettingsScreen(
    state: SettingsState,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onTheme: (PanelTheme) -> Unit,
    onLayout: (LayoutSetting) -> Unit,
    onProfile: (ProfileSetting) -> Unit,
    onPlayback: (PlaybackOutput) -> Unit,
    onQuality: (PlaybackQuality) -> Unit,
    onDownloadQuality: (DownloadQuality) -> Unit,
    userName: String,
    askAtLaunch: Boolean,
    onAskAtLaunch: () -> Unit,
    onSwitchUser: () -> Unit,
    modifier: Modifier = Modifier,
    languages: LanguageDefaults = LanguageDefaults(),
    onLanguages: (LanguageDefaults) -> Unit = {},
    updateLabel: String = UpdateState.Idle.label,
    onUpdate: (() -> Unit)? = {},
    homeSettings: (@Composable () -> Unit)? = null,
    onAutoplay: (EpisodeAutoplay) -> Unit = {},
    onIntroSkip: (MarkerSkip) -> Unit = {},
    onCreditsSkip: (MarkerSkip) -> Unit = {},
    onUnmeteredDownloads: (Boolean) -> Unit = {},
) {
    // Keep these above ScreenShell: switching layouts replaces its entire hero subtree.
    val theme = remember { FocusRequester() }
    val layout = remember { FocusRequester() }
    val display = remember { FocusRequester() }
    var chosen by remember { mutableStateOf(theme) }
    var section by rememberSaveable { mutableStateOf(Section.Account) }
    val active = remember { FocusRequester() }
    ScreenShell(
        destinations,
        selected,
        onSelect,
        artwork = {},
        hero = {
            when (state) {
                SettingsState.Loading -> {
                    Column {
                        PlayerText("Settings", style = PlayerTheme.type.headline)
                        Loading()
                    }
                }

                is SettingsState.Ready -> {
                    val settings = state.settings
                    if (!touch()) {
                        LaunchedEffect(settings.theme, settings.layout, settings.profile) {
                            if (section == Section.Theming) chosen.requestFocus() else active.requestFocus()
                        }
                    }
                    SettingsGroups(
                        section = section,
                        onSection = { section = it },
                        active = active,
                        showUpdates = onUpdate != null,
                        showHome = homeSettings != null,
                    ) {
                        when (section) {
                            Section.Home -> {
                                homeSettings?.invoke()
                            }

                            Section.Account -> {
                                Labelled(userName) { padding ->
                                    PlayerButton(ButtonAction("Switch user", onSwitchUser))
                                    FilterChip("Ask at launch", askAtLaunch, onAskAtLaunch, horizontalPadding = padding)
                                }
                            }

                            Section.Theming -> {
                                val profile =
                                    when (settings.profile) {
                                        ProfileSetting.Automatic -> state.detected
                                        ProfileSetting.Tv -> DisplayProfile.Tv
                                        ProfileSetting.Projector -> DisplayProfile.Projector
                                        ProfileSetting.Glasses -> DisplayProfile.Glasses
                                    }
                                Choices(
                                    label = "Theme",
                                    options = PanelTheme.entries,
                                    selected = settings.theme,
                                    name = { if (it == PanelTheme.Material) "Material" else "Glass" },
                                    onSelect = {
                                        chosen = theme
                                        onTheme(it)
                                    },
                                    focus = theme,
                                )
                                // Touch screens have their own layout and display profile.
                                ByInput(remote = {
                                    Choices(
                                        label = "Layout",
                                        options = LayoutSetting.entries,
                                        selected = settings.layout,
                                        name = { it.label(profile) },
                                        onSelect = {
                                            chosen = layout
                                            onLayout(it)
                                        },
                                        focus = layout,
                                    )
                                    Choices(
                                        label = "Display",
                                        options = ProfileSetting.entries,
                                        selected = settings.profile,
                                        name = { it.label(state.detected) },
                                        onSelect = {
                                            chosen = display
                                            onProfile(it)
                                        },
                                        focus = display,
                                    )
                                }, touch = {})
                            }

                            Section.Playback -> {
                                PlaybackSection(settings.playback, onPlayback)
                                PlaybackCueRows(settings.cues, onAutoplay, onIntroSkip, onCreditsSkip)
                            }

                            Section.Languages -> {
                                LanguageSection(languages, onLanguages)
                                SubtitleDefaults(settings.playback, onPlayback)
                            }

                            Section.Quality -> {
                                QualitySection(settings.quality, onQuality)
                                Choices(
                                    "Download quality",
                                    DownloadQuality.entries,
                                    settings.downloadQuality,
                                    DownloadQuality::label,
                                    onDownloadQuality,
                                )
                            }

                            Section.Downloads -> {
                                Choices(
                                    "Download network",
                                    listOf(false, true),
                                    settings.unmeteredDownloads,
                                    { if (it) "Unmetered only" else "Any network" },
                                    onUnmeteredDownloads,
                                )
                            }

                            Section.Updates -> {
                                if (onUpdate != null) UpdateRow(updateLabel, onUpdate)
                            }
                        }
                    }
                }
            }
        },
        rows = null,
        modifier = modifier,
    )
}

private enum class Section(
    val label: String,
) {
    Account("Account"),
    Home("Home"),
    Quality("Quality"),
    Theming("Theming"),
    Playback("Playback"),
    Languages("Languages & subtitles"),
    Downloads("Downloads"),
    Updates("Updates"),
}

@Composable
private fun SettingsGroups(
    section: Section,
    onSection: (Section) -> Unit,
    active: FocusRequester,
    showUpdates: Boolean,
    showHome: Boolean,
    content: @Composable () -> Unit,
) {
    val spacing = Arrangement.spacedBy(12.dp)
    val isTouch = touch()
    val controls = remember { FocusRequester() }
    val tabs = rememberScrollState()
    val reveal = remember { BringIntoViewRequester() }
    if (isTouch) {
        // Folding keeps the scroll offset, even when the selected tab is outside the narrower window.
        LaunchedEffect(section, tabs.viewportSize) { reveal.bringIntoView() }
    }
    Column(Modifier.fillMaxSize().wrapContentWidth().widthIn(max = 900.dp), verticalArrangement = spacing) {
        PlayerText("Settings", style = PlayerTheme.type.headline)
        Row(
            Modifier.frostedEdges(tabs).horizontalScroll(tabs).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Section.entries.forEach { tab ->
                if (!showUpdates && tab == Section.Updates) return@forEach
                if (!showHome && tab == Section.Home) return@forEach
                TopicTab(
                    tab.label,
                    section == tab,
                    { if (isTouch) onSection(tab) else controls.requestFocus() },
                    modifier =
                        Modifier
                            .then(
                                if (section ==
                                    tab
                                ) {
                                    Modifier.focusRequester(active).bringIntoViewRequester(reveal)
                                } else {
                                    Modifier
                                },
                            ).focusProperties { down = controls }
                            .onFocusChanged { if (!isTouch && it.isFocused) onSection(tab) },
                )
            }
        }
        // Up from the first control returns to its own tab, not whichever happens to be above it.
        key(section) {
            Column(
                Modifier
                    .focusRequester(controls)
                    .focusProperties {
                        onExit = { if (requestedFocusDirection == FocusDirection.Up) active.requestFocus() }
                    }.focusGroup()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
                verticalArrangement = spacing,
            ) {
                content()
            }
        }
    }
}

@Composable
internal fun UpdateRow(
    label: String,
    onUpdate: () -> Unit,
) {
    Labelled("App updates") { PlayerButton(ButtonAction(label, onUpdate)) }
}

/**
 * Everything that applies when an original opens, so a change takes effect at the next playback.
 * Switches sit in one row of chips that are on when the switch is on; a setting with several
 * values goes below as its own [Choices] row.
 */
@Composable
internal fun PlaybackSection(
    playback: PlaybackOutput,
    onPlayback: (PlaybackOutput) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Labelled("Playback") { horizontalPadding ->
            FilterChip(
                label = "Match frame rate",
                selected = playback.matchFrameRate,
                onClick = { onPlayback(playback.copy(matchFrameRate = !playback.matchFrameRate)) },
                horizontalPadding = horizontalPadding,
            )
            FilterChip(
                label = "Audio passthrough",
                selected = playback.audioPassthrough,
                onClick = { onPlayback(playback.copy(audioPassthrough = !playback.audioPassthrough)) },
                horizontalPadding = horizontalPadding,
            )
        }
        Choices("Speed", PlaybackSpeed.entries, playback.speed, { "${it.rate.toString().removeSuffix(".0")}×" }, {
            onPlayback(playback.copy(speed = it))
        })
    }
}

@Composable
internal fun QualitySection(
    quality: PlaybackQuality,
    onQuality: (PlaybackQuality) -> Unit,
) {
    val options = listOf(Resolution.SD, Resolution.HD, Resolution.FULL_HD, Resolution.UHD)
    Choices("Lowest quality", options, quality.lowest, ::qualityLabel, {
        onQuality(PlaybackQuality(it, minOf(it, quality.highest)))
    })
    Choices("Highest quality", options, quality.highest, ::qualityLabel, {
        onQuality(PlaybackQuality(maxOf(it, quality.lowest), it))
    })
}

@Composable
internal fun SubtitleDefaults(
    playback: PlaybackOutput,
    onPlayback: (PlaybackOutput) -> Unit,
) {
    val style = playback.subtitles

    fun update(value: SubtitleStyle) = onPlayback(playback.copy(subtitles = value))
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Choices("Subtitle size", SubtitleStyle.Size.entries, style.size, {
            if (it ==
                SubtitleStyle.Size.ExtraLarge
            ) {
                "Extra large"
            } else {
                it.name
            }
        }, {
            update(style.copy(size = it))
        })
        Choices("Colour", SubtitleStyle.Colour.entries, style.colour, { it.name }, { update(style.copy(colour = it)) })
        Choices("Background", SubtitleStyle.Background.entries, style.background, {
            it.name
        }, { update(style.copy(background = it)) })
        Choices(
            "Position",
            SubtitleStyle.Position.entries,
            style.position,
            { it.name },
            { update(style.copy(position = it)) },
        )
    }
}

@Composable
internal fun PlaybackCueRows(
    cues: PlaybackCues,
    onAutoplay: (EpisodeAutoplay) -> Unit,
    onIntroSkip: (MarkerSkip) -> Unit,
    onCreditsSkip: (MarkerSkip) -> Unit,
) {
    Choices("Episode autoplay", EpisodeAutoplay.entries, cues.autoplay, {
        it.seconds?.let { seconds -> "$seconds s" }
            ?: "Off"
    }, onAutoplay)
    Choices("Skip intro", MarkerSkip.entries, cues.intro, { it.name }, onIntroSkip)
    Choices("Skip credits", MarkerSkip.entries, cues.credits, { it.name }, onCreditsSkip)
}

private fun qualityLabel(resolution: Resolution) =
    when (resolution) {
        Resolution.SD -> "SD"
        Resolution.HD -> "720p"
        Resolution.FULL_HD -> "1080p"
        Resolution.UHD -> "4K"
        Resolution.UNKNOWN -> "Unknown"
    }

@Composable
private fun <T> Choices(
    label: String,
    options: List<T>,
    selected: T,
    name: (T) -> String,
    onSelect: (T) -> Unit,
    focus: FocusRequester? = null,
) {
    Labelled(label) { horizontalPadding ->
        options.forEach { option ->
            val on = option == selected
            FilterChip(
                label = name(option),
                selected = on,
                onClick = { onSelect(option) },
                modifier = if (on && focus != null) Modifier.focusRequester(focus) else Modifier,
                horizontalPadding = if (options.size > 5) 8.dp else horizontalPadding,
            )
        }
    }
}

/**
 * One setting: its name in a column on the left and its chips beside it, so the page reads as a form.
 * The input is fixed for the device, so only one branch ever composes [chips].
 */
@Suppress("ktlint:compose:content-slot-reused")
@Composable
internal fun Labelled(
    label: String,
    chips: @Composable (Dp) -> Unit,
) {
    ByInput(
        remote = {
            BoxWithConstraints {
                // Keep the same D-pad rows in Floating's narrower, glass-safe panel.
                val compact = maxWidth < 700.dp
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlayerText(
                        label,
                        Modifier.width(if (compact) 128.dp else 200.dp),
                        style = PlayerTheme.type.title,
                        color = PlayerTheme.colors.onSurfaceVariant,
                    )
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        chips(if (compact) 12.dp else 16.dp)
                    }
                }
            }
        },
        // A phone is too narrow for the label column: the name sits above chips that scroll sideways.
        touch = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PlayerText(label, style = PlayerTheme.type.title, color = PlayerTheme.colors.onSurfaceVariant)
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) { chips(12.dp) }
            }
        },
    )
}

private fun LayoutSetting.label(profile: DisplayProfile) =
    when (this) {
        LayoutSetting.Automatic -> "Automatic · ${LayoutSetting.Automatic.resolve(profile).label()}"
        LayoutSetting.Backdrop -> "Backdrop"
        LayoutSetting.TonalRail -> "Tonal rail"
        LayoutSetting.Floating -> "Floating"
    }

private fun Layout.label() =
    when (this) {
        Layout.Backdrop -> "Backdrop"
        Layout.TonalRail -> "Tonal rail"
        Layout.Floating -> "Floating"
    }

private fun ProfileSetting.label(detected: DisplayProfile) =
    when (this) {
        ProfileSetting.Automatic -> "Automatic · ${detected.label()}"
        ProfileSetting.Tv -> "TV"
        ProfileSetting.Projector -> "Projector"
        ProfileSetting.Glasses -> "Glasses"
    }

private fun DisplayProfile.label() =
    when (this) {
        DisplayProfile.Tv -> "TV"
        DisplayProfile.Projector -> "Projector"
        DisplayProfile.Glasses -> "Glasses"
    }
