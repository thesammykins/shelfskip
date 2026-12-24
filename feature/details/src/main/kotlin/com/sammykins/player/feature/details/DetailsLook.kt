package com.sammykins.player.feature.details

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.core.content.edit
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.ToggleRow
import com.sammykins.player.core.designsystem.showsFocus
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind

/** What a viewer can add to Details, or keep off it. Everything starts off. */
internal enum class DetailsOption(
    val label: String,
) {
    Rating("Rating"),
    Format("File format"),
    HideUnwatched("Hide unwatched pictures and plots"),
    Theme("Theme music"),
}

/** One viewer's choices on this device. */
internal class DetailsLook(
    context: Context,
    private val viewer: String,
) {
    private val store = context.getSharedPreferences("details-look", Context.MODE_PRIVATE)
    var options by mutableStateOf(
        store.getStringSet(viewer, null).orEmpty().mapNotNullTo(mutableSetOf()) { name ->
            DetailsOption.entries.find { it.name == name }
        } as Set<DetailsOption>,
    )
        private set

    fun toggle(option: DetailsOption) {
        options = if (option in options) options - option else options + option
        store.edit { putStringSet(viewer, options.mapTo(mutableSetOf()) { it.name }) }
    }
}

/** An episode this viewer hasn't started, so its still and summary would give the story away. */
internal val Title.unseen get() = kind is TitleKind.Episode && !watched && offsetMs == 0L

/** Without what shows this episode's story. Its show's artwork stays, unlike Jellyfin's own for the episode. */
internal fun Title.veiled(): Title =
    if (unseen) {
        copy(summary = null, still = null, backdrop = backdrop?.takeUnless { it.path.startsWith("$id/") })
    } else {
        this
    }

@Composable
internal fun CustomiseDetails(
    options: Set<DetailsOption>,
    toggle: (DetailsOption) -> Unit,
    close: () -> Unit,
) {
    val first = remember { FocusRequester() }
    DialogPanel("Customise Details") {
        DetailsOption.entries.forEachIndexed { i, option ->
            val focus = if (i == 0) Modifier.focusRequester(first) else Modifier
            ToggleRow(option.label, option in options, { toggle(option) }, focus)
        }
        PlayerButton(ButtonAction("Done", close, cue = Cue.Back))
        val focusOnOpen = showsFocus()
        LaunchedEffect(Unit) { if (focusOnOpen) first.requestFocus() }
    }
}
