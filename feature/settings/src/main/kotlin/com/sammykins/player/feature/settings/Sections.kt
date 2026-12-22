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
import com.sammykins.player.core.designsystem.ToggleRow
import com.sammykins.player.core.designsystem.panelScroll
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.ConversionPermission
import com.sammykins.player.model.ConversionRule
import com.sammykins.player.model.EpisodeAutoplay
import com.sammykins.player.model.MarkerSkip
import com.sammykins.player.model.PlaybackCues
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Resolution
import com.sammykins.player.model.StreamConversion
import com.sammykins.player.playback.LanguageDefaults
import com.sammykins.player.playback.LanguagePreferences
import com.sammykins.player.playback.PlaybackOutput
import com.sammykins.player.playback.PlaybackSpeed
import com.sammykins.player.playback.SubtitleMode
import com.sammykins.player.playback.SubtitleSample
import com.sammykins.player.playback.SubtitleStyle
import kotlinx.coroutines.launch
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
) {
    val options = { listOf(Resolution.SD, Resolution.HD, Resolution.FULL_HD, Resolution.UHD) }
    Picker("Highest quality", quality.highest, options, ::qualityLabel) {
        onQuality(PlaybackQuality(maxOf(it, quality.lowest), it))
    }
    Picker("Lowest quality", quality.lowest, options, ::qualityLabel) {
        onQuality(PlaybackQuality(it, minOf(it, quality.highest)))
    }
    if (onConversion != null) {
        for (rule in ConversionRule.entries) {
            val title =
                when (rule) {
                    ConversionRule.Compatibility -> "Convert if Original fails"
                    ConversionRule.AutoQuality -> "Auto quality"
                }
            Picker(title, conversion[rule], { ConversionPermission.entries }, {
                if (it == ConversionPermission.Ask) "Ask first" else it.name
            }) { onConversion(rule, it) }
            if (saveFailed == rule) PlayerText("Couldn’t save this choice. Try again.")
        }
    }
    Picker("Speed", playback.speed, { PlaybackSpeed.entries }, { "${it.rate.toString().removeSuffix(".0")}×" }) {
        onPlayback(playback.copy(speed = it))
    }
    Picker(
        "Audio language",
        languages.audio,
        ::languageOptions,
        { if (it == null) "Original language" else languageName(it) },
    ) { onLanguages(languages.copy(audio = it)) }
    ToggleRow("Match frame rate", playback.matchFrameRate, {
        onPlayback(playback.copy(matchFrameRate = !playback.matchFrameRate))
    })
    ToggleRow("Audio passthrough", playback.audioPassthrough, {
        onPlayback(playback.copy(audioPassthrough = !playback.audioPassthrough))
    })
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
    Picker("Show subtitles", languages.mode, { SubtitleMode.entries }, {
        if (it == SubtitleMode.Foreign) "Foreign audio only" else it.name
    }) { onLanguages(languages.copy(mode = it)) }
    Picker("Subtitle language", languages.subtitles, ::languageOptions, ::languageName) {
        onLanguages(languages.copy(subtitles = it))
    }
    if (showProvider) {
        SubtitleProviderRow(
            playback.subtitleProvider,
        ) { onPlayback(playback.copy(subtitleProvider = it)) }
    }
    Picker("Subtitle size", style.size, { SubtitleStyle.Size.entries }, {
        if (it == SubtitleStyle.Size.ExtraLarge) "Extra large" else it.name
    }) { update(style.copy(size = it)) }
    Picker("Colour", style.colour, { SubtitleStyle.Colour.entries }, { it.name }) { update(style.copy(colour = it)) }
    Picker("Background", style.background, {
        SubtitleStyle.Background.entries
    }, { it.name }) { update(style.copy(background = it)) }
    Picker("Position", style.position, {
        SubtitleStyle.Position.entries
    }, { it.name }) { update(style.copy(position = it)) }
}

private fun languageName(code: String?) = code?.let { Locale.forLanguageTag(it).displayLanguage } ?: "Automatic"

private fun languageOptions(): List<String?> = listOf(null) + LanguagePreferences.orderedLanguages()

@Composable
internal fun PlaybackCueRows(
    cues: PlaybackCues,
    onAutoplay: (EpisodeAutoplay) -> Unit,
    onIntroSkip: (MarkerSkip) -> Unit,
    onCreditsSkip: (MarkerSkip) -> Unit,
    modifier: Modifier = Modifier,
    showMarkers: Boolean = true,
) {
    Picker("Episode autoplay", cues.autoplay, { EpisodeAutoplay.entries }, {
        it.seconds?.let { seconds -> "$seconds s" }
            ?: "Off"
    }, onAutoplay)
    if (!showMarkers) return
    Picker("Skip intro", cues.intro, { MarkerSkip.entries }, { it.name }, onIntroSkip)
    Box(modifier) { Picker("Skip credits", cues.credits, { MarkerSkip.entries }, { it.name }, onCreditsSkip) }
}

@Composable
internal fun UpdateSection(
    state: UpdateState,
    onUpdate: () -> Unit,
    onBack: () -> Unit,
) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val remoteScroll =
        Modifier.onPreviewKeyEvent {
            val direction =
                when (it.key) {
                    Key.DirectionDown -> if (scroll.canScrollForward) 1 else return@onPreviewKeyEvent false
                    Key.DirectionUp -> if (scroll.canScrollBackward) -1 else return@onPreviewKeyEvent false
                    else -> return@onPreviewKeyEvent false
                }
            if (it.type == KeyEventType.KeyDown) {
                scope.launch { scroll.scrollBy(direction * scroll.viewportSize / 2f) }
            }
            true
        }
    val incompatible = state is UpdateState.Incompatible
    if (!incompatible || !touch()) {
        // Removing the focused row on TV sends focus back to the first settings category.
        PreferenceRow(
            "App updates",
            if (incompatible) "Back" else state.label,
            if (incompatible) onBack else onUpdate,
            remoteScroll,
        )
    }
    if (incompatible || state.changes.isNotBlank()) {
        Column(Modifier.panelScroll(scroll).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PlayerText(if (incompatible) state.label else "What changed", style = PlayerTheme.type.title)
            if (incompatible) {
                PlayerText(
                    "This copy needs an update signed with its original key. " +
                        "Keep it installed to retain your downloads and settings.",
                )
            } else {
                state.changes
                    .lineSequence()
                    .filter { it.isNotBlank() }
                    .forEach { PlayerText(it.removePrefix("- ")) }
            }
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
        Picker("Layout", settings.layout, { LayoutSetting.entries }, { it.label(profile) }, onLayout)
        Picker("Display", settings.profile, { ProfileSetting.entries }, { it.label(detected) }, onProfile)
    }
}

private fun qualityLabel(resolution: Resolution) =
    when (resolution) {
        Resolution.SD -> "SD"
        Resolution.HD -> "720p"
        Resolution.FULL_HD -> "1080p"
        Resolution.UHD -> "4K"
        Resolution.UNKNOWN -> "Unknown"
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
