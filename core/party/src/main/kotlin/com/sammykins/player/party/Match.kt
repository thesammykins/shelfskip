package com.sammykins.player.party

import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleKind
import com.sammykins.player.plex.PlexServer
import kotlinx.serialization.Serializable
import kotlin.math.abs

/** Only this description leaves the host. Never serialise a library record or a part. */
@Serializable
data class PartyItem(
    val name: String,
    val duration: Long,
    val edition: String? = null,
    val identity: String? = null,
    val year: Int? = null,
    val series: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
) {
    init {
        require(name.isNotBlank() && duration in 1..86400000L)
        // Keeps every sealed message within the relay's frame limit.
        require(listOfNotNull(name, edition, series).all { it.length <= 200 })
        if (series == null) {
            require(season == null && episode == null)
        } else {
            require(series.isNotBlank() && season != null && episode != null)
        }
    }

    fun sameLength(ms: Long) = ms > 0 && abs(ms - duration) <= 1000

    fun matches(local: PartyItem): Boolean {
        if (season != local.season || episode != local.episode || !sameLength(local.duration)) return false
        if (!edition.orEmpty().trim().equals(local.edition.orEmpty().trim(), true)) return false
        if (identity != null && local.identity != null) return identity == local.identity
        return name.trim().equals(local.name.trim(), true) && (year == null || local.year == null || year == local.year)
    }
}

class LocalOriginal(
    val details: TitleDetails,
    val part: MediaPart,
) {
    /** Only the room's members can compute the identity, and it differs in every room. */
    fun item(room: PartySession): PartyItem {
        val title = details.title
        val episode = title.kind as? TitleKind.Episode
        require(episode != null || title.kind is TitleKind.Movie)
        return PartyItem(
            name = title.name,
            duration = part.durationMs ?: title.durationMs,
            edition = part.edition,
            identity = title.guid?.let(room::identity),
            year = (title.kind as? TitleKind.Movie)?.year,
            series = episode?.show,
            season = episode?.season,
            episode = episode?.episode,
        )
    }
}

sealed interface Match {
    data object ChooseTitle : Match

    data object Missing : Match

    data object DifferentCut : Match

    data class Ambiguous(
        val choices: List<LocalOriginal>,
    ) : Match

    data class Found(
        val original: LocalOriginal,
    ) : Match
}

/** One instance per guest per room. Library keys stay scoped to the connected viewer. */
class PartyLibrary(
    private val server: PlexServer,
    private val quality: PlaybackQuality,
) {
    private val shows = mutableMapOf<String, String>()

    fun match(
        room: PartySession,
        item: PartyItem,
        selected: Title? = null,
    ): Match {
        val candidates =
            if (item.series == null) {
                if (selected?.kind !is TitleKind.Movie) return Match.ChooseTitle
                listOf(selected)
            } else {
                val show =
                    selected?.takeIf { it.kind is TitleKind.Show }?.id
                        ?: shows[item.series] ?: return Match.ChooseTitle
                server
                    .children(show)
                    .filter { (it.kind as? TitleKind.Season)?.index == item.season }
                    .flatMap { server.children(it.id) }
                    .filter {
                        val ep = it.kind as? TitleKind.Episode
                        ep != null && ep.season == item.season && ep.episode == item.episode
                    }
            }
        val originals =
            candidates.flatMap { title ->
                val details = server.details(title.id)
                details.versions.mapNotNull { version ->
                    version.parts.singleOrNull()?.let { LocalOriginal(details, it) }
                }
            }
        if (originals.isEmpty()) return Match.Missing
        val matching = originals.filter { item.matches(it.item(room)) }
        if (matching.isEmpty()) return Match.DifferentCut
        if (item.series != null && selected?.kind is TitleKind.Show) shows[item.series] = selected.id
        val preferred =
            matching.filter { candidate ->
                val versions = candidate.details.versions.filter { it.parts.singleOrNull() == candidate.part }
                quality.preferred(versions) != null
            }
        return preferred.singleOrNull()?.let(Match::Found) ?: Match.Ambiguous(matching)
    }
}
