package com.sammykins.player.core.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.sammykins.player.model.DownloadQuality
import com.sammykins.player.model.SaveActions
import com.sammykins.player.model.SaveState
import com.sammykins.player.model.StorageChoice
import com.sammykins.player.model.gigabytes

@Composable
fun QualityChips(
    selected: DownloadQuality,
    select: (DownloadQuality) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DownloadQuality.entries.forEach { quality ->
            FilterChip(quality.label, quality == selected, { select(quality) }, horizontalPadding = 10.dp)
        }
    }
}

@Composable
fun StorageChips(
    storage: StorageChoice,
    select: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        storage.labels.forEachIndexed { i, label ->
            FilterChip(label, i == storage.chosen, { select(i) }, horizontalPadding = 10.dp)
        }
    }
}

/** Confirms saving a season, show, playlist or collection: the titles and space it needs, or why it can't start. */
@Composable
fun SaveDialog(
    save: SaveState,
    actions: SaveActions,
) {
    PlayerDialog(onDismissRequest = actions::close) { SaveChoices(save, actions) }
}

@Composable
private fun SaveChoices(
    save: SaveState,
    actions: SaveActions,
) {
    DialogPanel("Download ${save.name}") {
        val focus = remember { FocusRequester() }
        var action: ButtonAction? = null
        when (save) {
            is SaveState.Checking -> {
                val total = save.total
                if (total != null && total > 0) {
                    val progress = "Checking ${save.checked} of ${count(total, save.noun)}"
                    PlayerText(progress, style = PlayerTheme.type.readout)
                    MediaProgress(save.checked.toFloat() / total, active = true)
                } else {
                    PlayerText("Checking ${save.noun}s")
                }
            }

            is SaveState.Failed -> {
                PlayerText("Couldn’t check the ${save.noun}s")
                action = ButtonAction("Retry", actions::retry, primary = true)
            }

            is SaveState.Plan -> {
                save.storage?.let { StorageChips(it, actions::selectPlace) }
                if (save.converts) QualityChips(save.quality, actions::select)
                PlanText(save)
                if (save.fitting > 0) {
                    val label = "Download ${save.fitting}" + if (save.fits) "" else " that fit"
                    action = ButtonAction(label, actions::start, PlayerIcons.Download, primary = true)
                }
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            action?.let { PlayerButton(it, Modifier.focusRequester(focus)) }
            actions.widen?.let { PlayerButton(ButtonAction("Whole show", it)) }
            val done = action == null && save is SaveState.Plan
            PlayerButton(
                ButtonAction(if (done) "Done" else "Back", actions::close, cue = Cue.Back),
                if (action == null) Modifier.focusRequester(focus) else Modifier,
            )
        }
        // Focus moves to the main action once the check finishes.
        LaunchedEffect(save::class, action != null) { focus.requestFocus() }
    }
}

@Composable
private fun PlanText(save: SaveState.Plan) {
    val skipped =
        listOfNotNull(
            save.saved.takeIf { it > 0 }?.let { "$it already saved" },
            save.noOriginal.takeIf { it > 0 }?.let { "$it without a single-file original" },
        )
    val muted = PlayerTheme.colors.onSurfaceVariant
    if (save.sizes.isEmpty()) {
        PlayerText(if (save.saved > 0) "Every ${save.noun} is saved or queued" else "No ${save.noun}s to save")
        if (skipped.isNotEmpty()) PlayerText(skipped.joinToString(" · "), color = muted)
        return
    }
    val estimate = if (save.quality == DownloadQuality.Original) "" else " · estimated"
    PlayerText(
        "${count(save.sizes.size, save.noun)} · ${gigabytes(save.neededBytes)}$estimate",
        style = PlayerTheme.type.title,
    )
    val free = save.freeBytes
    if (free != null) Capacity(save)
    if (save.originalBytes < save.neededBytes) {
        PlayerText("Originals take less space · ${gigabytes(save.originalBytes)}")
    }
    val room =
        when {
            free == null -> "Storage unavailable"
            save.fits -> "${gigabytes(free - save.neededBytes)} left after"
            save.limited -> "${gigabytes(free.coerceAtLeast(0))} left in your storage limit"
            save.storage != null -> "${gigabytes(free.coerceAtLeast(0))} free"
            else -> "${gigabytes(free.coerceAtLeast(0))} free on this device"
        }
    val first = "the first ${save.fitting} take ${gigabytes(save.sizes.take(save.fitting).sum())}"
    val partly = listOfNotNull(first.takeIf { !save.fits && save.fitting > 0 })
    PlayerText((listOf(room) + partly + skipped).joinToString(" · "), color = muted)
}

/** One segment per title in queue order, or a continuous track when the gaps wouldn't fit. */
@Composable
private fun Capacity(save: SaveState.Plan) {
    val fit = PlayerTheme.colors.primary
    val rest = PlayerTheme.colors.onSurface.copy(alpha = 0.22f)
    Canvas(Modifier.fillMaxWidth().height(16.dp)) {
        val count = save.sizes.size
        val step = size.width / count
        if (step < 5.dp.toPx()) {
            val radius = CornerRadius(size.height / 2)
            val filled = step * save.fitting
            if (filled > 0f) drawRoundRect(fit, size = Size(filled, size.height), cornerRadius = radius)
            val start = if (filled == 0f) 0f else filled + 2.dp.toPx()
            if (start < size.width) {
                drawRoundRect(rest, Offset(start, 0f), Size(size.width - start, size.height), radius)
            }
        } else {
            val width = step - 2.dp.toPx()
            repeat(count) { i ->
                drawRoundRect(
                    if (i < save.fitting) fit else rest,
                    Offset(step * i, 0f),
                    Size(width, size.height),
                    CornerRadius(3.dp.toPx()),
                )
            }
        }
    }
}

private fun count(
    n: Int,
    noun: String,
) = "$n $noun${if (n == 1) "" else "s"}"

private fun examplePlan(
    count: Int,
    free: Long?,
    saved: Int = 0,
    noun: String = "episode",
    name: String = "Season 1",
) = SaveState.Plan(name, noun, List(count) { 4_230_000_000 }, count * 4_230_000_000, saved, 0, free)

private class ExampleActions(
    whole: Boolean,
) : SaveActions {
    override val widen = {}.takeIf { whole }

    override fun select(quality: DownloadQuality) = Unit

    override fun selectPlace(index: Int) = Unit

    override fun retry() = Unit

    override fun start() = Unit

    override fun close() = Unit
}

@Composable
private fun SaveExample(save: SaveState) =
    DialogPreview {
        SaveChoices(save, ExampleActions(save is SaveState.Plan && save.sizes.isNotEmpty() && save.noun == "episode"))
    }

@Preview(widthDp = 560, heightDp = 260)
@Composable
private fun SaveChecking() = SaveExample(SaveState.Checking("Season 1", "episode", 9, 23))

@Preview(widthDp = 560, heightDp = 260)
@Composable
private fun SaveFailed() = SaveExample(SaveState.Failed("Season 1", "episode"))

@Preview(widthDp = 560, heightDp = 260)
@Composable
private fun SaveFits() = SaveExample(examplePlan(15, 210_000_000_000, saved = 8))

@Preview(widthDp = 560, heightDp = 260)
@Composable
private fun SavePlaylist() = SaveExample(examplePlan(6, 210_000_000_000, noun = "title", name = "Rainy afternoons"))

@Preview(widthDp = 360, heightDp = 360)
@Composable
private fun SaveConverted() =
    SaveExample(
        examplePlan(15, 58_400_000_000).copy(
            sizes = List(15) { 2_520_000_000 },
            quality = DownloadQuality.FullHD,
        ),
    )

@Preview(widthDp = 560, heightDp = 260)
@Composable
private fun SaveTooBig() = SaveExample(examplePlan(23, 58_400_000_000))

@Preview(widthDp = 560, heightDp = 300)
@Composable
private fun SaveToCard() =
    SaveExample(
        examplePlan(23, 58_400_000_000).copy(
            converts = false,
            storage = StorageChoice(listOf("This device · 12.1 GB free", "SD card · 58.4 GB free"), 1),
        ),
    )

@Preview(widthDp = 560, heightDp = 260)
@Composable
private fun SaveAllSaved() = SaveExample(examplePlan(0, 210_000_000_000, saved = 23))
