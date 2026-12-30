package com.sammykins.player.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.DialogPreview
import com.sammykins.player.core.designsystem.DisplayProfile
import com.sammykins.player.core.designsystem.Input
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.MenuPanel
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.WideRow
import com.sammykins.player.jellyfin.Jellyfin
import com.sammykins.player.jellyfin.JellyfinError
import com.sammykins.player.jellyfin.LibraryListing
import com.sammykins.player.jellyfin.browseSections
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.MediaVersion
import com.sammykins.player.model.PairedCopy
import com.sammykins.player.model.PairedProvider
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.SectionKind
import com.sammykins.player.model.Title
import com.sammykins.player.model.label
import com.sammykins.player.model.pairedTitles
import com.sammykins.player.playback.PlaybackProgress
import com.sammykins.player.playback.withPendingProgress
import com.sammykins.player.plex.LibraryPage
import com.sammykins.player.plex.PlexHttpException
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

private sealed interface SourceRead<out T> {
    data object Waiting : SourceRead<Nothing>

    data object Unavailable : SourceRead<Nothing>

    data object Refused : SourceRead<Nothing>

    data class Ready<T>(
        val value: T,
    ) : SourceRead<T>
}

private val <T> SourceRead<T>.ready get() = (this as? SourceRead.Ready)?.value

private suspend fun <T> readSource(load: () -> T): SourceRead<T> =
    withContext(Dispatchers.IO) {
        try {
            SourceRead.Ready(load())
        } catch (error: CancellationException) {
            throw error
        } catch (_: IllegalArgumentException) {
            // A reply that doesn't parse is that server's problem, not a reason to close the app.
            SourceRead.Unavailable
        } catch (error: IOException) {
            if ((error as? PlexHttpException)?.status in setOf(401, 403, 498) ||
                (error as? JellyfinError)?.status in setOf(401, 403)
            ) {
                SourceRead.Refused
            } else {
                SourceRead.Unavailable
            }
        }
    }

@Composable
private fun PairRow(
    label: String,
    current: Boolean = false,
    onClick: () -> Unit,
) {
    WideRow(onClick, Modifier.fillMaxWidth(), current = current) { PlayerText(label) }
}

@Composable
private fun SourceMessage(
    source: String,
    state: SourceRead<*>,
) {
    when (state) {
        SourceRead.Waiting -> Loading()
        SourceRead.Unavailable -> PlayerText("$source unavailable")
        SourceRead.Refused -> PlayerText("$source access refused")
        is SourceRead.Ready -> Unit
    }
}

private fun LibrarySection.canPair() = kind == SectionKind.Movies || kind == SectionKind.Shows

@Composable
private fun PairSources(
    pair: LibraryPair,
    source: PairedProvider?,
    select: (PairedProvider?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PairRow("Combined", current = source == null) { select(null) }
        PairRow("Plex · ${pair.plex.name}", current = source == PairedProvider.Plex) { select(PairedProvider.Plex) }
        PairRow("Jellyfin · ${pair.jellyfin.name}", current = source == PairedProvider.Jellyfin) {
            select(PairedProvider.Jellyfin)
        }
    }
}

@Composable
fun EditLibraryPairs(
    plex: PlexServer?,
    jellyfin: Jellyfin?,
    current: LibraryPairs?,
    close: () -> Unit,
    modifier: Modifier = Modifier,
    save: (LibraryPairs?) -> Unit,
) {
    val left by produceState<SourceRead<List<LibrarySection>>>(SourceRead.Waiting, plex) {
        value = if (plex == null) SourceRead.Unavailable else readSource { plex.sections().filter { it.canPair() } }
    }
    val right by produceState<SourceRead<List<LibrarySection>>>(SourceRead.Waiting, jellyfin) {
        value =
            if (jellyfin ==
                null
            ) {
                SourceRead.Unavailable
            } else {
                readSource {
                    jellyfin.checkViewer()
                    jellyfin.browseSections().filter { it.canPair() }
                }
            }
    }
    var pairs by remember(plex, jellyfin, current) { mutableStateOf(current?.pairs.orEmpty()) }
    var selectedPlex by remember(plex) { mutableStateOf<LibrarySection?>(null) }
    var selectedJellyfin by remember(jellyfin) { mutableStateOf<LibrarySection?>(null) }
    val p = selectedPlex
    val j = selectedJellyfin
    val step =
        when {
            p == null -> "Pair libraries"
            j == null -> "Choose Jellyfin library"
            else -> "Preferred copy"
        }
    val back = {
        when {
            j != null -> selectedJellyfin = null
            p != null -> selectedPlex = null
            else -> close()
        }
    }
    PlayerDialog(back) {
        MenuPanel(step, modifier) {
            SourceMessage("Plex", left)
            SourceMessage("Jellyfin", right)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    p == null -> {
                        items(pairs) { pair ->
                            PairRow("${pair.plex.name} · ${pair.jellyfin.name} · ${pair.preferred.label}") {
                                selectedPlex = pair.plex
                                selectedJellyfin = pair.jellyfin
                            }
                        }
                        items(
                            left.ready.orEmpty().filter { section ->
                                pairs.none { it.plex.id == section.id }
                            },
                        ) { section ->
                            PairRow(section.name) { selectedPlex = section }
                        }
                        val plexId = current?.plex ?: plex?.storageId
                        val jellyfinId = current?.jellyfin ?: jellyfin?.storageId
                        if (pairs.isNotEmpty() && plexId != null && jellyfinId != null) {
                            item { PairRow("Done") { save(LibraryPairs(plexId, jellyfinId, pairs)) } }
                        }
                        if (current != null) item { PairRow("Unpair libraries") { save(null) } }
                    }

                    j == null -> {
                        items(
                            right.ready.orEmpty().filter { section ->
                                section.kind == p.kind && pairs.none { it.jellyfin.id == section.id }
                            },
                        ) { section -> PairRow(section.name) { selectedJellyfin = section } }
                    }

                    else -> {
                        items(PreferredCopy.entries) { choice ->
                            PairRow(choice.label) {
                                pairs = pairs.filterNot { it.plex.id == p.id } + LibraryPair(p, j, choice)
                                selectedPlex = null
                                selectedJellyfin = null
                            }
                        }
                        if (pairs.any { it.plex.id == p.id }) {
                            item {
                                PairRow("Remove pair") {
                                    pairs = pairs.filterNot { it.plex.id == p.id }
                                    selectedPlex = null
                                    selectedJellyfin = null
                                    if (pairs.isEmpty() && current != null) save(null)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class PairVersion(
    val copy: PairedCopy,
    val part: MediaPart,
    val title: Title,
    val version: MediaVersion,
)

@Composable
fun BrowseLibraryPairs(
    pairing: LibraryPairs,
    plex: PlexServer?,
    jellyfin: Jellyfin?,
    quality: PlaybackQuality,
    close: () -> Unit,
    openNative: (PairedCopy) -> Unit,
    modifier: Modifier = Modifier,
    play: (PairedProvider, Title, MediaPart, Long) -> Unit,
) {
    var pair by remember(pairing) { mutableStateOf<LibraryPair?>(null) }
    var source by remember(pair) { mutableStateOf<PairedProvider?>(null) }
    var item by remember(pair, source) { mutableStateOf<List<PairedCopy>?>(null) }
    val selected = pair
    val opened = item
    val back = {
        when {
            opened != null -> item = null
            selected != null -> pair = null
            else -> close()
        }
    }
    PlayerDialog(back) {
        MenuPanel(opened?.first()?.title?.name ?: selected?.plex?.name ?: "Paired libraries", modifier) {
            if (selected == null) {
                pairing.pairs.forEach { row -> PairRow("${row.plex.name} · ${row.jellyfin.name}") { pair = row } }
            } else if (opened != null) {
                PairedVersions(opened, selected.preferred, plex, jellyfin, quality, openNative, play)
            } else {
                val left by produceState<SourceRead<List<Title>>>(SourceRead.Waiting, plex, selected) {
                    value = SourceRead.Waiting
                    value =
                        if (plex == null) {
                            SourceRead.Unavailable
                        } else {
                            readSource {
                                if (plex.sections().none { it.id == selected.plex.id }) return@readSource emptyList()
                                var page: LibraryPage? = null
                                buildList {
                                    do {
                                        val next = plex.libraryPage(selected.plex, page)
                                        addAll(next.titles)
                                        page = next
                                    } while (next.nextOffset != null)
                                }
                            }
                        }
                }
                val right by produceState<SourceRead<List<Title>>>(SourceRead.Waiting, jellyfin, selected) {
                    value = SourceRead.Waiting
                    value =
                        if (jellyfin == null) {
                            SourceRead.Unavailable
                        } else {
                            readSource {
                                jellyfin.checkViewer()
                                if (jellyfin.browseSections().none {
                                        it.id == selected.jellyfin.id
                                    }
                                ) {
                                    return@readSource emptyList()
                                }
                                val listing = LibraryListing(jellyfin, selected.jellyfin)
                                var start: Int? = 0
                                buildList {
                                    while (start != null) {
                                        val next = listing.page(checkNotNull(start))
                                        addAll(next.titles)
                                        start = next.nextIndex
                                    }
                                }
                            }
                        }
                }
                val cards =
                    remember(left, right, source) {
                        pairedTitles(
                            left.ready
                                .orEmpty()
                                .takeUnless { source == PairedProvider.Jellyfin }
                                .orEmpty(),
                            right.ready
                                .orEmpty()
                                .takeUnless { source == PairedProvider.Plex }
                                .orEmpty(),
                        ).sortedBy {
                            it
                                .first()
                                .title.name
                                .lowercase()
                        }
                    }
                PairSources(selected, source) { source = it }
                if (source != PairedProvider.Jellyfin) SourceMessage("Plex", left)
                if (source != PairedProvider.Plex) SourceMessage("Jellyfin", right)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(cards) { copies ->
                        PairRow(copies.first().title.name) { item = copies }
                    }
                }
            }
        }
    }
}

@Composable
private fun PairedVersions(
    copies: List<PairedCopy>,
    preferred: PreferredCopy,
    plex: PlexServer?,
    jellyfin: Jellyfin?,
    quality: PlaybackQuality,
    openNative: (PairedCopy) -> Unit,
    play: (PairedProvider, Title, MediaPart, Long) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val reads =
        copies.map { copy ->
            androidx.compose.runtime.key(copy) {
                val versions by produceState<SourceRead<List<PairVersion>>>(SourceRead.Waiting, plex, jellyfin) {
                    value = SourceRead.Waiting
                    value =
                        readSource {
                            val details =
                                when (copy.provider) {
                                    PairedProvider.Plex -> {
                                        plex?.resolveTitle(copy.title.id, copy.title.guid)
                                    }

                                    PairedProvider.Jellyfin -> {
                                        jellyfin?.let {
                                            it.checkViewer()
                                            it.details(copy.title.id)
                                        }
                                    }
                                }
                            val storage =
                                when (copy.provider) {
                                    PairedProvider.Plex -> plex?.storageId
                                    PairedProvider.Jellyfin -> jellyfin?.storageId
                                }
                            if (details == null || storage == null) return@readSource emptyList()
                            // An unsent pause wins over the server's older place.
                            val current = PlaybackProgress(context, storage).withPendingProgress(details)
                            current.versions.mapNotNull { version ->
                                // Split files play only from their own library page, under Open in.
                                val part = version.parts.singleOrNull() ?: return@mapNotNull null
                                PairVersion(copy, part, current.owner(part), version)
                            }
                        }
                }
                copy to
                    if ((copy.provider == PairedProvider.Plex && plex == null) ||
                        (copy.provider == PairedProvider.Jellyfin && jellyfin == null)
                    ) {
                        SourceRead.Unavailable
                    } else {
                        versions
                    }
            }
        }
    val available = reads.flatMap { it.second.ready.orEmpty() }.distinctBy { it.copy.provider to it.part.id }
    val playable =
        available.filter {
            quality.accepts(
                it.part.video
                    ?.format
                    ?.resolution ?: com.sammykins.player.model.Resolution.UNKNOWN,
            )
        }
    val resume =
        playable
            .filter { it.title.offsetMs in 1 until it.title.durationMs }
            .maxByOrNull { it.title.lastViewedAtMs ?: 0L }
    val best =
        playable
            .sortedWith(
                compareBy<PairVersion> { it.copy.provider.name != preferred.name }
                    .thenBy {
                        it.part.video
                            ?.format
                            ?.resolution
                            ?.ordinal ?: Int.MAX_VALUE
                    },
            ).firstOrNull()

    fun start(row: PairVersion) = play(row.copy.provider, row.title, row.part, row.title.offsetMs)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        (resume ?: best)?.let { chosen -> item { PairRow(if (resume != null) "Resume" else "Play") { start(chosen) } } }
        if (available.isNotEmpty()) item { PlayerText("Versions") }
        items(available) { row ->
            val badge =
                listOfNotNull(
                    row.copy.provider.name,
                    row.part.edition,
                    row.part.video
                        ?.format
                        ?.resolution.label,
                    row.version.container,
                )
            PairRow(badge.joinToString(" · ")) { start(row) }
        }
        items(reads.filter { it.second is SourceRead.Ready }.map { it.first }.distinctBy { it.provider }) { copy ->
            PairRow("Open in ${copy.provider.name}") { openNative(copy) }
        }
        items(reads.distinctBy { it.first.provider }) { (copy, state) -> SourceMessage(copy.provider.name, state) }
    }
}

@Composable
private fun PairSourcesPreview(
    profile: DisplayProfile,
    input: Input,
) = DialogPreview(profile = profile, input = input) {
    val pair =
        LibraryPair(
            LibrarySection("1", "Films", SectionKind.Movies),
            LibrarySection("2", "Movies", SectionKind.Movies),
            PreferredCopy.Best,
        )
    MenuPanel(pair.plex.name) {
        PairSources(pair, null) {}
        SourceMessage("Jellyfin", SourceRead.Unavailable)
        PairRow("The Sample Film") {}
    }
}

@Preview(widthDp = 390, heightDp = 700)
@Composable
private fun PairSourcesPhone() = PairSourcesPreview(DisplayProfile.Tv, Input.Touch)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun PairSourcesTv() = PairSourcesPreview(DisplayProfile.Tv, Input.Remote)
