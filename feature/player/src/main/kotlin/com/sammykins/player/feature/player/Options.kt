package com.sammykins.player.feature.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.ChoiceRow
import com.sammykins.player.core.designsystem.FilterChip
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.PreferenceRow
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.playback.DialogueBoost
import com.sammykins.player.playback.PictureFit
import com.sammykins.player.playback.PlaybackSpeed
import com.sammykins.player.playback.PlaybackTrack
import com.sammykins.player.playback.SubtitleSample
import com.sammykins.player.playback.SubtitleStyle

internal data class Options(
    val speed: PlaybackSpeed = PlaybackSpeed.Normal,
    val audio: Long = 0,
    val subtitles: Long = 0,
    val style: SubtitleStyle = SubtitleStyle(),
    val sleep: SleepTimer = SleepTimer.Off,
    val passthrough: Boolean = false,
    val fixedColours: String? = null,
    val episode: Boolean = false,
    val dialogue: DialogueBoost = DialogueBoost.Off,
    val picture: PictureFit = PictureFit.Fit,
)

@Composable
internal fun OptionsRoute(
    model: PlayerModel,
    tracks: List<PlaybackTrack>,
    episode: Boolean,
    mobile: Boolean,
    close: () -> Unit,
    grouped: Boolean = false,
    stats: Boolean = false,
    toggleStats: () -> Unit = {},
) {
    val engine = model.engine
    val passthrough by engine.passthrough.collectAsState()
    val sleep by model.sleepTimer.collectAsState()
    val fixed =
        when (tracks.firstOrNull { it.selected && !it.audio }?.mime) {
            "text/x-ssa" -> "Set by ASS"
            "application/pgs", "application/vobsub", "application/dvbsubs" -> "Image subtitles"
            else -> null
        }
    var current by remember(engine, passthrough) {
        mutableStateOf(
            Options(
                engine.speed,
                engine.audioDelayMs,
                engine.subtitleDelayMs,
                engine.subtitleStyle,
                passthrough = passthrough,
                episode = episode,
                dialogue = engine.dialogue,
                picture = engine.pictureFit,
            ),
        )
    }
    LaunchedEffect(model, model.quality, model.switching, tracks.filter { it.selected }) {
        model.loadQualities()
    }
    val failure =
        when {
            model.originalStatus != null -> "${model.provider} couldn’t open Original (${model.originalStatus})."
            model.switchFailed -> "Couldn’t switch quality."
            else -> null
        }
    OptionsSheet(
        current.copy(sleep = sleep, fixedColours = fixed),
        { next ->
            if (next.speed != current.speed) engine.changeSpeed(next.speed)
            if (next.audio != current.audio) engine.audioDelayMs = next.audio
            if (next.subtitles != current.subtitles) engine.subtitleDelayMs = next.subtitles
            if (next.style != current.style) engine.subtitleStyle = next.style
            if (next.dialogue != current.dialogue) engine.dialogue = next.dialogue
            if (next.picture != current.picture) engine.pictureFit = next.picture
            if (next.sleep != sleep) model.setSleepTimer(next.sleep)
            current = next
        },
        mobile,
        close,
        model.quality,
        model.choices,
        model.switching,
        failure,
        model.conversionReason?.description,
        grouped,
        stats,
        toggleStats,
    ) {
        model.switchQuality(it)
    }
}

private enum class Setting(
    val label: String,
) {
    Quality("Quality"),
    Speed("Speed"),
    Sleep("Sleep timer"),
    Dialogue("Dialogue boost"),
    Picture("Picture size"),
    Size("Subtitle size"),
    Colour("Colour"),
    Background("Background"),
    Position("Position"),
}

@Composable
internal fun OptionsSheet(
    value: Options,
    change: (Options) -> Unit,
    mobile: Boolean,
    close: () -> Unit,
    quality: StreamQuality? = null,
    qualities: List<StreamQuality> = emptyList(),
    switching: Boolean = false,
    failure: String? = null,
    reason: String? = null,
    grouped: Boolean = false,
    stats: Boolean = false,
    toggleStats: () -> Unit = {},
    switch: (StreamQuality) -> Unit = {},
) {
    val first =
        if (grouped) {
            Setting.Picture
        } else if (value.passthrough) {
            Setting.Sleep
        } else {
            Setting.Speed
        }
    val showQuality = quality != null && (quality.profile != null || (quality in qualities && qualities.size > 1))
    var selected by remember(value.passthrough, value.fixedColours) { mutableStateOf(first) }
    var choosing by remember(value.passthrough, value.fixedColours) { mutableStateOf(false) }
    LaunchedEffect(showQuality) {
        if (!showQuality && selected == Setting.Quality) {
            selected = first
            choosing = false
        }
    }
    val focus = remember { FocusRequester() }
    val back = { if (choosing) choosing = false else close() }
    BackHandler(enabled = choosing && (mobile || !touch())) { choosing = false }
    val action =
        when {
            !mobile -> PanelAction.Close
            choosing -> PanelAction.BackToPlayback
            else -> PanelAction.Done
        }
    PlayerPanel(if (choosing) selected.label else "Playback", back, action = action) {
        val style = value.style
        val timers =
            listOf(SleepTimer.Off, SleepTimer.EndOfTitle) + listOf(15, 30, 45, 60, 90).map { SleepTimer.Minutes(it) }
        val styleChange = { updated: SubtitleStyle -> change(value.copy(style = updated)) }

        @Composable
        fun <T> Option(
            setting: Setting,
            choices: List<T>,
            current: T,
            label: (T) -> String,
            apply: (T) -> Unit,
        ) {
            if (choosing) {
                if (selected != setting) return
                choices.forEach { item ->
                    ChoiceRow(label(item), null, item == current, {
                        apply(item)
                        choosing = false
                    }, if (item == current) Modifier.focusRequester(focus) else Modifier)
                }
                return
            }
            val modifier = if (selected == setting) Modifier.focusRequester(focus) else Modifier
            PreferenceRow(
                setting.label,
                label(current),
                {
                    selected = setting
                    choosing = true
                },
                modifier.adjust { direction ->
                    apply(choices[(choices.indexOf(current) + direction).coerceIn(choices.indices)])
                },
            )
        }
        if (showQuality) {
            if (!choosing) {
                PreferenceRow("Quality", if (switching) "Switching…" else quality.label, {
                    if (!switching) {
                        selected = Setting.Quality
                        choosing = true
                    }
                }, if (selected == Setting.Quality) Modifier.focusRequester(focus) else Modifier)
            } else if (selected == Setting.Quality) {
                val available = if (quality in qualities) qualities else listOf(quality)
                StreamChoices(available, quality, focus, reason) {
                    choosing = false
                    switch(it)
                }
            }
        }
        if ((!choosing || selected == Setting.Quality) && failure != null && quality != null) {
            PlayerText("$failure The current stream hasn’t changed.", Modifier.padding(16.dp))
        }
        if (grouped) {
            // The group owns the playback clock and progression.
        } else if (value.passthrough) {
            if (!choosing) Locked("Speed", "Passthrough · 1×")
        } else {
            Option(Setting.Speed, PlaybackSpeed.entries, value.speed, {
                "${it.rate.toString().removeSuffix(".0")}×"
            }) { change(value.copy(speed = it)) }
        }
        if (!grouped) {
            Option(Setting.Sleep, timers, value.sleep, {
                when (it) {
                    SleepTimer.Off -> "Off"
                    SleepTimer.EndOfTitle -> if (value.episode) "End of episode" else "End of film"
                    is SleepTimer.Minutes -> "${it.count} min"
                }
            }) { change(value.copy(sleep = it)) }
        }
        Option(Setting.Picture, PictureFit.entries, value.picture, { it.name }) { change(value.copy(picture = it)) }
        if (value.passthrough) {
            if (!choosing) Locked("Dialogue boost", "Passthrough")
        } else {
            Option(Setting.Dialogue, DialogueBoost.entries, value.dialogue, { it.name }) {
                change(value.copy(dialogue = it))
            }
        }
        if (!choosing) {
            if (value.passthrough) {
                Locked(
                    "Audio delay",
                    "Passthrough",
                )
            } else {
                DelayRow("Audio delay", value.audio, 1000) {
                    change(value.copy(audio = it))
                }
            }
            DelayRow("Subtitle delay", value.subtitles, 30000) { change(value.copy(subtitles = it)) }
            if (value.audio != 0L || value.subtitles != 0L) {
                WideRow({
                    focus.requestFocus()
                    change(value.copy(audio = 0, subtitles = 0))
                }) { PlayerText("Reset timing", Modifier.fillMaxWidth(), style = PlayerTheme.type.label) }
            }
        }
        if (value.fixedColours == null && (!choosing || selected >= Setting.Size)) {
            SubtitleSample(style)
        }
        Option(Setting.Size, SubtitleStyle.Size.entries, style.size, {
            if (it ==
                SubtitleStyle.Size.ExtraLarge
            ) {
                "Extra large"
            } else {
                it.name
            }
        }) { styleChange(style.copy(size = it)) }
        if (value.fixedColours == null) {
            Option(
                Setting.Colour,
                SubtitleStyle.Colour.entries,
                style.colour,
                { it.name },
            ) { styleChange(style.copy(colour = it)) }
            Option(Setting.Background, SubtitleStyle.Background.entries, style.background, {
                it.name
            }) { styleChange(style.copy(background = it)) }
        } else if (!choosing) {
            Locked("Colour", value.fixedColours)
            Locked("Background", value.fixedColours)
        }
        Option(Setting.Position, SubtitleStyle.Position.entries, style.position, {
            it.name
        }) { styleChange(style.copy(position = it)) }
        if (!choosing) PreferenceRow("Stats for nerds", if (stats) "On" else "Off", toggleStats)
    }
    if (selected != Setting.Quality || showQuality) {
        LaunchedEffect(choosing, first, value.fixedColours) { focus.requestFocus() }
    }
}

@Composable
internal fun StreamChoices(
    qualities: List<StreamQuality>,
    quality: StreamQuality,
    focus: FocusRequester,
    reason: String? = null,
    switch: (StreamQuality) -> Unit,
) {
    for (item in qualities) {
        val modifier = if (item == quality) Modifier.focusRequester(focus) else Modifier
        val label = if (item.profile == null) "Original" else item.label
        ChoiceRow(label, item.detail, item == quality, { switch(item) }, modifier)
    }
    if (quality.profile != null) {
        PlayerText(reason ?: "You chose this quality.", Modifier.padding(16.dp))
    }
}

private fun Modifier.adjust(step: (Int) -> Unit) =
    onPreviewKeyEvent {
        val direction =
            when (it.key) {
                Key.DirectionLeft -> -1
                Key.DirectionRight -> 1
                else -> return@onPreviewKeyEvent false
            }
        if (it.type == KeyEventType.KeyDown) step(direction)
        true
    }

@Composable
private fun Locked(
    label: String,
    reason: String,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerText(
            label,
            Modifier.weight(1f),
            style = PlayerTheme.type.label,
            color = PlayerTheme.colors.onSurfaceVariant,
        )
        PlayerText(reason, style = PlayerTheme.type.caption, color = PlayerTheme.colors.onSurfaceVariant)
    }
}

@Composable
private fun DelayRow(
    label: String,
    ms: Long,
    limit: Long,
    change: (Long) -> Unit,
) {
    val step = { direction: Int -> change((ms + direction * 50L).coerceIn(-limit, limit)) }
    FlowRow(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(start = 20.dp, end = 8.dp, top = 2.dp, bottom = 2.dp)
            .adjust(step),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        PlayerText(label, Modifier.align(Alignment.CenterVertically).padding(end = 8.dp), PlayerTheme.type.bodyLarge)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip("−", false, { step(-1) }, Modifier.semantics { contentDescription = "$label earlier" })
            PlayerText(if (ms > 0) "+$ms ms" else "$ms ms", style = PlayerTheme.type.readout)
            FilterChip("+", false, { step(1) }, Modifier.semantics { contentDescription = "$label later" })
        }
    }
}
