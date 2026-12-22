package com.sammykins.player.feature.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.Panel
import com.sammykins.player.core.designsystem.PanelOver
import com.sammykins.player.core.designsystem.PanelShape
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.model.ConversionRule

@Composable
internal fun ConversionQuestion(
    rule: ConversionRule,
    reason: String,
    provider: String,
    answer: (Boolean) -> Unit,
) {
    val auto = rule == ConversionRule.AutoQuality
    val question = if (auto) "Turn on Auto quality?" else "Convert if Original fails?"
    DialogPanel(question, Modifier.widthIn(max = 440.dp)) {
        PlayerText(reason)
        PlayerText(
            if (auto) {
                "Let $provider lower quality for slow streams and try Original again later. Converted audio is stereo."
            } else {
                "Let $provider convert this video and others that won’t play. " +
                    "Keep the original video when possible. Converted audio is stereo."
            },
        )
        PlayerText("We’ll save your choice in Settings → Playback.")
        Actions(
            listOf(
                ButtonAction(if (auto) "Turn on" else "Allow conversion", { answer(true) }, primary = true),
                ButtonAction("Keep off", { answer(false) }),
            ),
        )
    }
}

@Composable
internal fun QualityMessage(notice: QualityNotice) {
    Panel(
        Modifier.widthIn(max = 410.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        over = PanelOver.Video,
        shape = PanelShape.Floating,
    ) {
        Column(
            Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PlayerText(notice.title, style = PlayerTheme.type.title)
            PlayerText(notice.reason)
        }
    }
}
