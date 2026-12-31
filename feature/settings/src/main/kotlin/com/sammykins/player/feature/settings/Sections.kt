package com.sammykins.player.feature.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.CatalogTheme
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.FilterChip
import com.sammykins.player.core.designsystem.Layout
import com.sammykins.player.core.designsystem.LayoutSetting
import com.sammykins.player.core.designsystem.PanelTheme
import com.sammykins.player.core.designsystem.PlayerBackground
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PosterBackground
import com.sammykins.player.core.designsystem.PreferenceRow
import com.sammykins.player.core.designsystem.ProfileSetting
import com.sammykins.player.core.designsystem.RowGroup
import com.sammykins.player.core.designsystem.ToggleRow
import com.sammykins.player.core.designsystem.panelScroll
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.ConversionPermission
import com.sammykins.player.model.ConversionRule
import com.sammykins.player.model.EpisodeAutoplay
import com.sammykins.player.model.FilmTrailers
import com.sammykins.player.model.HideControls
import com.sammykins.player.model.MarkerSkip
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Resolution
import com.sammykins.player.model.ResumeRewind
import com.sammykins.player.model.SkipLength
import com.sammykins.player.model.StillWatching
import com.sammykins.player.model.StreamConversion
import com.sammykins.player.model.label
import com.sammykins.player.playback.BufferSize
import com.sammykins.player.playback.DialogueBoost
import com.sammykins.player.playback.LanguageDefaults
import com.sammykins.player.playback.LanguagePreferences
import com.sammykins.player.playback.PictureFit
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.PlaybackSpeed
import com.sammykins.player.playback.SubtitleMode
import com.sammykins.player.playback.SubtitleSample
import com.sammykins.player.playback.SubtitleStyle
import kotlinx.coroutines.launch
import java.util.Date
import java.util.Locale

@Composable
internal fun PlaybackSection(
    playback: PlaybackOutput,
    onPlayback: (PlaybackOutput) -> Unit,
    quality: PlaybackQuality,
    onQuality: (PlaybackQuality) -> Unit,
    languages: LanguageDefaults,
    onLanguages: (LanguageDefaults) -> Unit,
    conversion: StreamConversion,
    onConversion: ((ConversionRule, ConversionPermission) -> Unit)?,
    saveFailed: ConversionRule? = null,
    extras: List<@Composable () -> Unit> = emptyList(),
) {
    val options = { listOf(Resolution.SD, Resolution.HD, Resolution.FULL_HD, Resolution.UHD) }
    RowGroup(
        buildList {
            add {
                Picker("Highest quality", quality.highest, options, { it.label.orEmpty() }) {
                    onQuality(PlaybackQuality(maxOf(it, quality.lowest), it))
                }
            }
            add {
                Picker("Lowest quality", quality.lowest, options, { it.label.orEmpty() }) {
                    onQuality(PlaybackQuality(it, minOf(it, quality.highest)))
                }
            }
            if (onConversion != null) {
                for (rule in ConversionRule.entries) {
                    add {
                        val title =
                            when (rule) {
                                ConversionRule.Compatibility -> "Convert if Original fails"
                                ConversionRule.AutoQuality -> "Auto quality"
                            }
                        Column {
                            Picker(title, conversion[rule], { ConversionPermission.entries }, {
                                if (it == ConversionPermission.Ask) "Ask first" else it.name
                            }) { onConversion(rule, it) }
                            if (saveFailed == rule) PlayerText("Couldn’t save this choice. Try again.")
                        }
                    }
                }
            }
        },
    )
    RowGroup(
        listOf(
            {
                Picker("Picture size", playback.pictureFit, { PictureFit.entries }, { it.name }) {
                    onPlayback(playback.copy(pictureFit = it))
                }
            },
            {
                BufferPicker(BufferSize.of(playback.buffer)) { onPlayback(playback.copy(buffer = it)) }
            },
            {
                ToggleRow("Match frame rate", playback.matchFrameRate, {
                    onPlayback(playback.copy(matchFrameRate = !playback.matchFrameRate))
                })
            },
            {
                Picker("Speed", playback.speed, { PlaybackSpeed.entries }, {
                    "${it.rate.toString().removeSuffix(".0")}×"
                }) { onPlayback(playback.copy(speed = it)) }
            },
        ),
    )
    RowGroup(
        listOf(
            {
                Picker(
                    "Audio language",
                    languages.audio,
                    ::languageOptions,
                    { if (it == null) "Original language" else languageName(it) },
                ) { onLanguages(languages.copy(audio = it)) }
            },
            {
                Picker("Dialogue boost", playback.dialogue, { DialogueBoost.entries }, { it.name }) {
                    onPlayback(playback.copy(dialogue = it))
                }
            },
            {
                ToggleRow("Audio passthrough", playback.audioPassthrough, {
                    onPlayback(playback.copy(audioPassthrough = !playback.audioPassthrough))
                })
            },
        ),
    )
    if (extras.isNotEmpty()) RowGroup(extras)
}

@Composable
internal fun SubtitleSection(
    languages: LanguageDefaults,
    onLanguages: (LanguageDefaults) -> Unit,
    playback: PlaybackOutput,
    onPlayback: (PlaybackOutput) -> Unit,
    showProvider: Boolean = true,
) {
    val style = playback.subtitles

    fun update(value: SubtitleStyle) = onPlayback(playback.copy(subtitles = value))
    SubtitleSample(style, visible = languages.mode != SubtitleMode.Off)
    RowGroup(
        buildList {
            add {
                Picker("Show subtitles", languages.mode, { SubtitleMode.entries }, {
                    if (it == SubtitleMode.Foreign) "Foreign audio only" else it.name
                }) { onLanguages(languages.copy(mode = it)) }
            }
            add {
                Picker("Subtitle language", languages.subtitles, ::languageOptions, ::languageName) {
                    onLanguages(languages.copy(subtitles = it))
                }
            }
            if (showProvider) {
                add {
                    SubtitleProviderRow(playback.subtitleProvider) {
                        onPlayback(playback.copy(subtitleProvider = it))
                    }
                }
            }
        },
    )
    RowGroup(
        listOf(
            {
                Picker("Subtitle size", style.size, { SubtitleStyle.Size.entries }, {
                    if (it == SubtitleStyle.Size.ExtraLarge) "Extra large" else it.name
                }) { update(style.copy(size = it)) }
            },
            {
                Picker("Colour", style.colour, { SubtitleStyle.Colour.entries }, { it.name }) {
                    update(style.copy(colour = it))
                }
            },
            {
                Picker("Background", style.background, { SubtitleStyle.Background.entries }, { it.name }) {
                    update(style.copy(background = it))
                }
            },
            {
                Picker("Position", style.position, { SubtitleStyle.Position.entries }, { it.name }) {
                    update(style.copy(position = it))
                }
            },
        ),
    )
}

private fun languageName(code: String?) = code?.let { Locale.forLanguageTag(it).displayLanguage } ?: "Automatic"

private fun languageOptions(): List<String?> = listOf(null) + LanguagePreferences.orderedLanguages()

@Composable
internal fun ControlRows(
    cues: PlaybackCues,
    onCues: (PlaybackCues) -> Unit,
    showTrailers: Boolean = false,
    quest: Boolean = false,
) {
    RowGroup(
        buildList {
            add {
                Picker("Skip back", cues.skipBack, { SkipLength.entries }, { "${it.seconds} s" }) {
                    onCues(cues.copy(skipBack = it))
                }
            }
            add {
                Picker("Skip forward", cues.skipForward, { SkipLength.entries }, { "${it.seconds} s" }) {
                    onCues(cues.copy(skipForward = it))
                }
            }
            add {
                Picker("Rewind on resume", cues.rewind, { ResumeRewind.entries }, {
                    if (it == ResumeRewind.Off) it.name else "${it.seconds} s"
                }) { onCues(cues.copy(rewind = it)) }
            }
            add {
                Picker("Hide controls after", cues.hideControls, { HideControls.entries }, { it.label }) {
                    onCues(cues.copy(hideControls = it))
                }
            }
            if (touch() && !quest) {
                add {
                    ToggleRow("Swipe for brightness and volume", cues.swipeLevels, {
                        onCues(cues.copy(swipeLevels = !cues.swipeLevels))
                    })
                }
            }
        },
    )
    RowGroup(
        listOf(
            {
                Picker("Skip intro", cues.intro, { MarkerSkip.entries }, { it.name }) {
                    onCues(cues.copy(intro = it))
                }
            },
            {
                Picker("Skip credits", cues.credits, { MarkerSkip.entries }, { it.name }) {
                    onCues(cues.copy(credits = it))
                }
            },
        ),
    )
    RowGroup(
        buildList {
            add {
                Picker("Episode autoplay", cues.autoplay, { EpisodeAutoplay.entries }, {
                    it.seconds?.let { seconds -> "$seconds s" } ?: "Off"
                }) { onCues(cues.copy(autoplay = it)) }
            }
            if (!quest) {
                add {
                    Picker("Ask “Still watching?”", cues.stillWatching, { StillWatching.entries }, {
                        when (it) {
                            StillWatching.Never -> "Never"
                            StillWatching.One -> "After 1 hour"
                            StillWatching.Two -> "After 2 hours"
                            StillWatching.Three -> "After 3 hours"
                        }
                    }) { onCues(cues.copy(stillWatching = it)) }
                }
            }
            if (showTrailers) {
                add {
                    Picker("Trailers before films", cues.trailers, { FilmTrailers.entries }, {
                        if (it == FilmTrailers.Off) it.name else it.count.toString()
                    }) { onCues(cues.copy(trailers = it)) }
                }
            }
        },
    )
}

@Composable
internal fun UpdateSection(
    state: UpdateState,
    onUpdate: () -> Unit,
    onBack: () -> Unit,
) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val fade = with(LocalDensity.current) { 16.dp.toPx() }
    val reader = remember(state.changes, fade) { NoteReader(scroll, scope, fade) }
    val incompatible = state is UpdateState.Incompatible
    if (!incompatible || !touch()) {
        // Removing the focused row on TV sends focus back to the first settings category.
        PreferenceRow(
            "App updates",
            if (incompatible) "Back" else state.label,
            if (incompatible) onBack else onUpdate,
            reader.rowModifier,
        )
    }
    val clock =
        android.text.format.DateFormat
            .getTimeFormat(LocalContext.current)
    val message = updateMessage(state) { clock.format(Date(it)).lowercase(Locale.getDefault()) }
    if (message != null || state.changes.isNotBlank()) {
        // The message scrolls with the notes, so on TV the notes keep the whole panel once it scrolls away.
        Column(
            reader.notesModifier.panelScroll(scroll).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (message != null) {
                message.first?.let { PlayerText(it, style = PlayerTheme.type.title) }
                PlayerText(message.second)
            }
            if (!incompatible && state.changes.isNotBlank()) {
                PlayerText("What changed", style = PlayerTheme.type.title)
                ReleaseNotes(state.changes, reader)
            }
        }
    }
}

/** What the update row's outcome means and what to do next, as an optional title and a sentence. */
internal fun updateMessage(
    state: UpdateState,
    time: (Long) -> String,
): Pair<String?, String>? {
    val build = (state as? UpdateState.Failed)?.release?.build
    return when (state) {
        is UpdateState.Current -> {
            if (state.installed > state.latest) {
                null to "This copy, 0.1.${state.installed}, is newer than the latest release, 0.1.${state.latest}."
            } else {
                null to "0.1.${state.latest} is the latest release."
            }
        }

        UpdateState.Incompatible -> {
            state.label to
                "This copy needs an update signed with its original key. " +
                "Keep it installed to retain your downloads and settings."
        }

        is UpdateState.Failed -> {
            when (val problem = state.problem) {
                UpdateProblem.Offline -> {
                    if (build == null) {
                        "Can’t reach GitHub" to "Check this device’s internet connection, then try again."
                    } else {
                        "Download stopped" to "Nothing was installed. Check the connection, then download again."
                    }
                }

                is UpdateProblem.Limited -> {
                    "GitHub is limiting checks" to
                        "Too many update checks came from this network. " +
                        (problem.until?.let { "Try again after ${time(it)}." } ?: "Try again later.")
                }

                is UpdateProblem.Publishing -> {
                    "0.1.${problem.build} is still being published" to "Try again in a few minutes."
                }

                UpdateProblem.Mismatch -> {
                    "Download rejected" to
                        "The file didn’t match the signed 0.1.$build release, so Shelfskip deleted it and " +
                        "installed nothing. If this happens again, send a report from Report a problem."
                }

                UpdateProblem.NoInstaller -> {
                    "No installer on this device" to
                        "Download shelfskip.apk from github.com/thesammykins/shelfskip/releases/latest in a " +
                        "browser or downloader app, then choose Update."
                }

                is UpdateProblem.Unexpected -> {
                    "Update didn’t finish" to
                        "GitHub sent something this version doesn’t understand (${problem.detail}). " +
                        "Try again, and if it keeps happening, send a report from Report a problem."
                }
            }
        }

        else -> {
            null
        }
    }
}

@Composable
internal fun AppearanceSection(
    settings: Settings,
    detected: DisplayProfile,
    onTheme: (PanelTheme) -> Unit,
    onBackground: (PosterBackground) -> Unit,
    onLayout: (LayoutSetting) -> Unit,
    onProfile: (ProfileSetting) -> Unit,
) {
    Picker("Theme", settings.theme, { PanelTheme.entries }, { it.name }, onTheme)
    if (PlayerTheme.hasPosterBackground) {
        val poster = ImageBitmap.imageResource(R.drawable.appearance_poster)
        CatalogTheme(poster) {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))) {
                PlayerBackground(Modifier.matchParentSize())
                Row(
                    Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Image(poster, null, Modifier.size(56.dp, 84.dp).clip(RoundedCornerShape(8.dp)))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PlayerText("Background", style = PlayerTheme.type.bodyLarge)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            PosterBackground.entries.forEach { option ->
                                FilterChip(option.name, option == settings.background, { onBackground(option) })
                            }
                        }
                    }
                }
            }
        }
    }
    if (!touch()) {
        val profile = if (settings.profile == ProfileSetting.Automatic) detected else settings.profile.resolve(null)
        RowGroup(
            listOf(
                { Picker("Layout", settings.layout, { LayoutSetting.entries }, { it.label(profile) }, onLayout) },
                { Picker("Display", settings.profile, { ProfileSetting.entries }, { it.label(detected) }, onProfile) },
            ),
        )
    }
}

private fun LayoutSetting.label(profile: DisplayProfile) =
    (if (this == LayoutSetting.Automatic) "Automatic · " else "") + resolve(profile).label()

private fun Layout.label() =
    when (this) {
        Layout.Backdrop -> "Backdrop"
        Layout.TonalRail -> "Tonal rail"
        Layout.Floating -> "Floating"
    }

private fun ProfileSetting.label(detected: DisplayProfile) =
    if (this == ProfileSetting.Automatic) "Automatic · ${detected.label()}" else resolve(null).label()

private fun DisplayProfile.label() =
    when (this) {
        DisplayProfile.Tv -> "TV"
        DisplayProfile.Projector -> "Projector"
        DisplayProfile.Glasses -> "Glasses"
    }
