package com.sammykins.player.feature.settings

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.LayoutSetting
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.NavDestination
import com.sammykins.player.core.designsystem.NavItem
import com.sammykins.player.core.designsystem.Panel
import com.sammykins.player.core.designsystem.PanelTheme
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PosterBackground
import com.sammykins.player.core.designsystem.PreferenceRow
import com.sammykins.player.core.designsystem.ProfileSetting
import com.sammykins.player.core.designsystem.ScreenShell
import com.sammykins.player.core.designsystem.ToggleRow
import com.sammykins.player.core.designsystem.ToolbarButton
import com.sammykins.player.core.designsystem.panelScroll
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.ConversionPermission
import com.sammykins.player.model.ConversionRule
import com.sammykins.player.model.DownloadLimit
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.playback.LanguageDefaults
import com.sammykins.player.playback.PlaybackOutput

@Immutable
sealed interface SettingsState {
    data object Loading : SettingsState

    data class Ready(
        val settings: Settings,
        val detected: DisplayProfile,
    ) : SettingsState
}

internal enum class Category(
    val item: NavDestination,
) {
    Playback(NavDestination("Playback", PlayerIcons.Play)),
    Controls(NavDestination("Controls", PlayerIcons.Forward10)),
    Subtitles(NavDestination("Subtitles", PlayerIcons.Subtitles)),
    Downloads(NavDestination("Downloads", PlayerIcons.Download)),
    Appearance(NavDestination("Appearance", PlayerIcons.Appearance)),
    Account(NavDestination("Account", PlayerIcons.Account)),
    Updates(NavDestination("App updates", PlayerIcons.Refresh)),
    Report(NavDestination("Report a problem", PlayerIcons.Info)),
}

@Composable
internal fun SettingsScreen(
    state: SettingsState,
    destinations: List<NavDestination>,
    selected: Int,
    onSelect: (Int) -> Unit,
    onTheme: (PanelTheme) -> Unit,
    onBackground: (PosterBackground) -> Unit,
    onLayout: (LayoutSetting) -> Unit,
    onProfile: (ProfileSetting) -> Unit,
    onPlayback: (PlaybackOutput) -> Unit,
    onQuality: (PlaybackQuality) -> Unit,
    onConversion: ((ConversionRule, ConversionPermission) -> Unit)?,
    onDownloadQuality: (DownloadQuality) -> Unit,
    userName: String,
    askAtLaunch: Boolean?,
    onAskAtLaunch: () -> Unit,
    onSwitchUser: () -> Unit,
    modifier: Modifier = Modifier,
    conversionSaveFailed: ConversionRule? = null,
    plex: Boolean = true,
    trailers: Boolean = false,
    languages: LanguageDefaults = LanguageDefaults(),
    onLanguages: (LanguageDefaults) -> Unit = {},
    update: UpdateState = UpdateState.Idle,
    onUpdate: (() -> Unit)? = {},
    homeSettings: (@Composable (close: () -> Unit) -> Unit)? = null,
    onParty: (() -> Unit)? = null,
    onParties: (Boolean) -> Unit = {},
    onAirPlay: ((Boolean) -> Unit)? = null,
    onPlayWithScreenOff: ((Boolean) -> Unit)? = null,
    onCues: (PlaybackCues) -> Unit = {},
    onUnmeteredDownloads: (Boolean) -> Unit = {},
    onDownloadLimit: (DownloadLimit) -> Unit = {},
    onSavedArtwork: (SavedArtwork) -> Unit = {},
    artworkBytes: Long = 0,
    onClearArtwork: () -> Unit = {},
    report: ReportState? = null,
    onReport: (ReportAction) -> Unit = {},
) {
    val cog = remember { FocusRequester() }
    val categories = remember { FocusRequester() }
    val credits = remember { FocusRequester() }
    var editing by rememberSaveable { mutableStateOf(false) }
    ScreenShell(
        destinations,
        selected,
        onSelect = {
            if (it == selected && state is SettingsState.Ready) {
                if (!editing) categories.requestFocus()
                editing = false
            } else {
                onSelect(it)
            }
        },
        selectedFocus = cog,
        content = {
            when (state) {
                SettingsState.Loading -> {
                    Loading()
                }

                is SettingsState.Ready -> {
                    SettingsPanes(
                        cog,
                        categories,
                        editing,
                        { editing = it },
                        showUpdates = onUpdate != null,
                        showReport = report != null,
                        credits = credits.takeIf { plex },
                    ) { category ->
                        val settings = state.settings
                        when (category) {
                            Category.Playback -> {
                                PlaybackSection(
                                    settings.playback,
                                    onPlayback,
                                    settings.quality,
                                    onQuality,
                                    languages,
                                    onLanguages,
                                    settings.conversion,
                                    onConversion,
                                    conversionSaveFailed,
                                )
                                if (onPlayWithScreenOff != null) {
                                    ToggleRow("Play with screen off", settings.playWithScreenOff == true, {
                                        onPlayWithScreenOff(settings.playWithScreenOff != true)
                                    })
                                }
                                if (onAirPlay != null) {
                                    ToggleRow("AirPlay (experimental)", settings.airPlay, {
                                        onAirPlay(!settings.airPlay)
                                    })
                                }
                                PlaybackCueRows(
                                    settings.cues,
                                    onCues,
                                    Modifier.focusRequester(credits),
                                    showMarkers = plex,
                                    showTrailers = trailers,
                                )
                            }

                            Category.Controls -> {
                                ControlRows(settings.cues, onCues)
                            }

                            Category.Subtitles -> {
                                SubtitleSection(
                                    languages,
                                    onLanguages,
                                    settings.playback,
                                    onPlayback,
                                    showProvider = plex,
                                )
                            }

                            Category.Downloads -> {
                                Picker("Download quality", settings.downloadQuality, {
                                    DownloadQuality.entries
                                }, DownloadQuality::label, onDownloadQuality)
                                Picker("Download network", settings.unmeteredDownloads, { listOf(false, true) }, {
                                    if (it) "Unmetered only" else "Any network"
                                }, onUnmeteredDownloads)
                                Picker("Storage limit", settings.downloadLimit, {
                                    DownloadLimit.entries
                                }, DownloadLimit::label, onDownloadLimit)
                                val artwork = remember { FocusRequester() }
                                Box(Modifier.focusRequester(artwork)) {
                                    Picker("Save artwork", settings.savedArtwork, {
                                        SavedArtwork.entries
                                    }, SavedArtwork::label, onSavedArtwork)
                                }
                                if (artworkBytes > 0) {
                                    val size = Formatter.formatShortFileSize(LocalContext.current, artworkBytes)
                                    PreferenceRow("Clear saved artwork", size, {
                                        // This row goes away once nothing is saved.
                                        artwork.requestFocus()
                                        onClearArtwork()
                                    })
                                }
                            }

                            Category.Appearance -> {
                                AppearanceSection(settings, state.detected, onTheme, onBackground, onLayout, onProfile)
                                if (homeSettings != null) {
                                    var open by rememberSaveable { mutableStateOf(false) }
                                    PreferenceRow("Home shelves", "Edit", { open = true })
                                    if (open) {
                                        val close = { open = false }
                                        PlayerDialog(close) {
                                            homeSettings(close)
                                        }
                                    }
                                }
                            }

                            Category.Account -> {
                                PreferenceRow("Switch user", userName, onSwitchUser)
                                if (askAtLaunch !=
                                    null
                                ) {
                                    ToggleRow("Ask at launch", askAtLaunch, onClick = onAskAtLaunch)
                                }
                                if (onParty != null) {
                                    ToggleRow("Watch parties (experimental)", settings.parties, {
                                        onParties(!settings.parties)
                                    })
                                    if (settings.parties) PreferenceRow("Watch party", "Start or join", onParty)
                                }
                            }

                            Category.Updates -> {
                                if (onUpdate != null) UpdateSection(update, onUpdate) { editing = false }
                            }

                            Category.Report -> {
                                if (report != null) ReportSection(report, onReport)
                            }
                        }
                    }
                }
            }
        },
        modifier = modifier,
    )
}

@Composable
internal fun SettingsPanes(
    cog: FocusRequester,
    categories: FocusRequester,
    editing: Boolean,
    onEdit: (Boolean) -> Unit,
    showUpdates: Boolean = true,
    showReport: Boolean = true,
    credits: FocusRequester? = null,
    content: @Composable (Category) -> Unit,
) {
    val isTouch = touch()
    val feedback = PlayerTheme.feedback
    val detail = remember { FocusRequester() }
    var current by rememberSaveable { mutableStateOf(Category.Playback) }
    var inside by remember { mutableStateOf(false) }
    var detailFocused by remember { mutableStateOf(false) }
    val bottom =
        if (isTouch) {
            Modifier.windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom),
            )
        } else {
            Modifier
        }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .then(bottom)
            .onFocusChanged { inside = it.hasFocus }
            .focusGroup(),
    ) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val split = maxWidth >= 540.dp * scale
        val listScroll = rememberScrollState()
        val detailScroll = key(current) { rememberScrollState() }
        LaunchedEffect(editing, split) {
            if (!isTouch && !(editing && detailFocused)) (if (editing) detail else categories).requestFocus()
        }
        BackHandler(enabled = if (isTouch) !split && editing else inside) {
            if (editing) {
                feedback.play(Cue.Back)
                onEdit(false)
            } else if (cog.requestFocus()) {
                feedback.play(Cue.Back)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!split && editing) {
                    PlayerButton(
                        ButtonAction("Back", { onEdit(false) }, PlayerIcons.Back, iconOnly = true, cue = Cue.Back),
                    )
                }
                PlayerText(
                    if (!split && editing) current.item.label else "Settings",
                    Modifier.weight(1f),
                    style = PlayerTheme.type.headline,
                )
                if (credits != null && !isTouch && split && scale < 1.3f && current == Category.Playback &&
                    detailScroll.maxValue > 0
                ) {
                    ToolbarButton(PlayerIcons.Down, "Skip credits", { credits.requestFocus() })
                }
            }
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (split || !editing) {
                    val width = if (split) Modifier.width(196.dp * scale) else Modifier.fillMaxWidth()
                    Column(width.panelScroll(listScroll).padding(6.dp)) {
                        Category.entries.forEach { category ->
                            if (!showUpdates && category == Category.Updates) return@forEach
                            if (!showReport && category == Category.Report) return@forEach
                            val selected = category == current
                            val enter = {
                                current = category
                                onEdit(true)
                            }
                            NavItem(
                                category.item,
                                selected = split && selected,
                                labelled = true,
                                onClick = enter,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .then(if (selected) Modifier.focusRequester(categories) else Modifier)
                                        .onFocusChanged {
                                            if (it.isFocused) {
                                                current = category
                                                onEdit(false)
                                            }
                                        }.onPreviewKeyEvent {
                                            if (it.key != Key.DirectionRight) return@onPreviewKeyEvent false
                                            if (it.type == KeyEventType.KeyDown) {
                                                enter()
                                                feedback.move(it)
                                            }
                                            true
                                        },
                            )
                        }
                    }
                }
                if (split || editing) {
                    key(current) {
                        Column(
                            Modifier
                                .weight(1f)
                                .then(
                                    // These two scroll their own text under a row that keeps focus.
                                    if (current == Category.Updates || current == Category.Report) {
                                        Modifier
                                    } else {
                                        Modifier.panelScroll(detailScroll)
                                    },
                                ).padding(horizontal = 10.dp, vertical = if (isTouch) 10.dp else 6.dp)
                                .focusRequester(detail)
                                .onFocusChanged {
                                    detailFocused = it.hasFocus
                                    if (it.hasFocus) onEdit(true)
                                }.focusProperties {
                                    onExit = {
                                        if (requestedFocusDirection == FocusDirection.Left) {
                                            if (split) categories.requestFocus() else onEdit(false)
                                        }
                                    }
                                }.focusGroup(),
                            verticalArrangement = Arrangement.spacedBy(if (isTouch) 6.dp else 4.dp),
                        ) { content(current) }
                    }
                }
            }
        }
    }
}
