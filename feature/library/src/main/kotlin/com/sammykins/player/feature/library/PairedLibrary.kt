package com.sammykins.player.feature.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import com.sammykins.player.core.designsystem.ChoiceMenu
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

internal sealed interface SourceRead<out T> {
    data object Waiting : SourceRead<Nothing>

    data object Unavailable : SourceRead<Nothing>

    data object Refused : SourceRead<Nothing>

    data class Ready<T>(
        val value: T,
    ) : SourceRead<T>
}

private val <T> SourceRead<T>.ready get() = (this as? SourceRead.Ready)?.value

internal suspend fun <T> readSource(load: () -> T): SourceRead<T> =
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

/** The library of the same kind that is most likely the same one: the same name, or the only one. */
private fun suggestion(
    plex: LibrarySection,
    choices: List<LibrarySection>,
): LibrarySection? {
    val same = choices.filter { it.kind == plex.kind }
    return same.find { it.name.equals(plex.name, ignoreCase = true) } ?: same.singleOrNull()
}

/** Every Plex film and show library, with its pair or the pair it could have. Changes save at once. */
@Composable
fun LibraryPairsSection(
    plex: PlexServer?,
    jellyfin: Jellyfin?,
    current: LibraryPairs?,
    modifier: Modifier = Modifier,
    save: (LibraryPairs?) -> Unit,
) {
    val left by produceState<SourceRead<List<LibrarySection>>>(SourceRead.Waiting, plex) {
        value = if (plex == null) SourceRead.Unavailable else readSource { plex.sections().filter { it.canPair() } }
    }
    val right by produceState<SourceRead<List<LibrarySection>>>(SourceRead.Waiting, jellyfin) {
        value =
            if (jellyfin == null) {
                SourceRead.Unavailable
            } else {
                readSource {
                    jellyfin.checkViewer()
                    jellyfin.browseSections().filter { it.canPair() }
                }
            }
    }
    PairList(left, right, current?.pairs.orEmpty(), modifier) { rows ->
        val plexId = current?.plex ?: plex?.storageId ?: return@PairList
        val jellyfinId = current?.jellyfin ?: jellyfin?.storageId ?: return@PairList
        save(if (rows.isEmpty()) null else LibraryPairs(plexId, jellyfinId, rows))
    }
}

@Composable
private fun PairList(
    left: SourceRead<List<LibrarySection>>,
    right: SourceRead<List<LibrarySection>>,
    pairs: List<LibraryPair>,
    modifier: Modifier = Modifier,
    store: (List<LibraryPair>) -> Unit,
) {
    var choosing by remember(pairs) { mutableStateOf<LibrarySection?>(null) }
    var preferring by remember(pairs) { mutableStateOf<LibraryPair?>(null) }

    val free = right.ready.orEmpty().filter { section -> pairs.none { it.jellyfin.id == section.id } }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PlayerText("Paired libraries show as one in Library")
        SourceMessage("Plex", left)
        SourceMessage("Jellyfin", right)
        pairs.forEach { pair ->
            PairRow("Plex “${pair.plex.name}” and Jellyfin “${pair.jellyfin.name}” · Unpair") {
                store(pairs - pair)
            }
            PairRow("Play first from: ${pair.preferred.label}") { preferring = pair }
        }
        left.ready.orEmpty().filter { section -> pairs.none { it.plex.id == section.id } }.forEach { section ->
            val match = suggestion(section, free)
            if (match != null) {
                PairRow("Pair “${section.name}” with Jellyfin “${match.name}”") {
                    store(pairs + LibraryPair(section, match, PreferredCopy.Best))
                }
            }
            if (free.any { it.kind == section.kind && it != match }) {
                PairRow("Pair “${section.name}” with another library") { choosing = section }
            }
        }
    }
    choosing?.let { section ->
        PlayerDialog({ choosing = null }) {
            MenuPanel("Jellyfin library") {
                free.filter { it.kind == section.kind }.forEach { other ->
                    PairRow(other.name) {
                        choosing = null
                        store(pairs + LibraryPair(section, other, PreferredCopy.Best))
                    }
                }
            }
        }
    }
    preferring?.let { pair ->
        PlayerDialog({ preferring = null }) {
            ChoiceMenu("Play first from", PreferredCopy.entries, pair.preferred, { it.label }) { choice ->
                preferring = null
                store(pairs.map { if (it == pair) it.copy(preferred = choice) else it })
            }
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
    PlayerDialog(close) {
        MenuPanel("Pair libraries", modifier) {
            LibraryPairsSection(plex, jellyfin, current, Modifier.verticalScroll(rememberScrollState()), save)
        }
    }
}

private data class PairVersion(
    val copy: PairedCopy,
    val part: MediaPart,
    val title: Title,
    val version: MediaVersion,
)

/** Every copy of one title, with Resume first. */
@Composable
fun PairedVersionsDialog(
    copies: List<PairedCopy>,
    preferred: PreferredCopy,
    plex: PlexServer?,
    jellyfin: Jellyfin?,
    quality: PlaybackQuality,
    close: () -> Unit,
    openNative: (PairedCopy) -> Unit,
    play: (PairedProvider, Title, MediaPart, Long) -> Unit,
) {
    PlayerDialog(close) {
        MenuPanel("Versions") {
            PairedVersions(copies, preferred, plex, jellyfin, quality, openNative, play)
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
private fun PairListPreview(input: Input) =
    DialogPreview(profile = DisplayProfile.Tv, input = input) {
        val films = LibrarySection("1", "Films", SectionKind.Movies)
        val shows = LibrarySection("2", "TV shows", SectionKind.Shows)
        val movies = LibrarySection("3", "Movies", SectionKind.Movies)
        val series = LibrarySection("4", "TV shows", SectionKind.Shows)
        MenuPanel("Pair libraries") {
            PairList(
                SourceRead.Ready(listOf(films, shows)),
                SourceRead.Ready(listOf(movies, series)),
                listOf(LibraryPair(films, movies, PreferredCopy.Best)),
            ) {}
        }
    }

@Preview(widthDp = 390, heightDp = 700)
@Composable
private fun PairListPhone() = PairListPreview(Input.Touch)

@Preview(widthDp = 960, heightDp = 540)
@Composable
private fun PairListTv() = PairListPreview(Input.Remote)
