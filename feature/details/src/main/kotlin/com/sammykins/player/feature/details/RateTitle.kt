package com.sammykins.player.feature.details

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.DialogPreview
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.showsFocus
import com.sammykins.player.model.STARS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Plex keeps half stars, which other Plex apps can set. */
internal fun stars(value: Float): String {
    val halves = (value * 2).roundToInt()
    val count = if (halves % 2 == 0) "${halves / 2}" else "${halves / 2}.5"
    return if (halves == 2) "1 star" else "$count stars"
}

private enum class Saving { No, Yes, Failed }

@Composable
internal fun RateTitle(
    name: String,
    stars: Float?,
    rate: suspend (Int?) -> Unit,
    close: () -> Unit,
) {
    var saving by remember { mutableStateOf(Saving.No) }
    val scope = rememberCoroutineScope()
    PlayerDialog(close.takeUnless { saving == Saving.Yes }) {
        RatePanel(name, stars, saving, close) { chosen ->
            if (saving == Saving.Yes) return@RatePanel
            saving = Saving.Yes
            scope.launch {
                try {
                    rate(chosen)
                    close()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    saving = Saving.Failed
                }
            }
        }
    }
}

@Composable
private fun RatePanel(
    name: String,
    stars: Float?,
    saving: Saving,
    close: () -> Unit,
    rate: (Int?) -> Unit,
) {
    DialogPanel(name) {
        if (saving == Saving.Yes) {
            Loading()
            return@DialogPanel
        }
        if (saving == Saving.Failed) PlayerText("Couldn’t save your rating.")
        val first = remember { FocusRequester() }
        // On a remote the stars fill up to the one in focus, as they will once it's chosen.
        var pointed by remember { mutableStateOf<Int?>(null) }
        val halves = ((pointed?.toFloat() ?: stars ?: 0f) * 2).roundToInt()
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (star in 1..STARS) {
                val icon =
                    when {
                        halves >= star * 2 -> PlayerIcons.Star
                        halves == star * 2 - 1 -> PlayerIcons.StarHalf
                        else -> PlayerIcons.StarOutline
                    }
                val start = star == (stars?.roundToInt() ?: 1).coerceIn(1, STARS)
                PlayerButton(
                    ButtonAction(stars(star.toFloat()), { rate(star) }, icon, iconOnly = true),
                    (if (start) Modifier.focusRequester(first) else Modifier).onFocusChanged {
                        if (it.isFocused) {
                            pointed = star
                        } else if (pointed == star) {
                            pointed = null
                        }
                    },
                )
            }
        }
        if (stars != null) PlayerButton(ButtonAction("Remove rating", { rate(null) }))
        PlayerButton(ButtonAction("Cancel", close, cue = Cue.Back))
        val focusOnOpen = showsFocus()
        LaunchedEffect(Unit) { if (focusOnOpen) first.requestFocus() }
    }
}

@Preview(widthDp = 420, heightDp = 340)
@Composable
private fun Rated() = DialogPreview { RatePanel("Night Current", 3.5f, Saving.No, {}, {}) }

@Preview(widthDp = 420, heightDp = 300)
@Composable
private fun RateFailed() = DialogPreview { RatePanel("Night Current", null, Saving.Failed, {}, {}) }
