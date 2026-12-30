package com.sammykins.player.jellyfin

import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind

/** Use the same numbered seasons as Details, including Specials and seasons in another matched library. */
fun Jellyfin.watchSeasons(show: Title): List<Title> {
    require(show.kind is TitleKind.Show)
    checkShow(show.id, show.name)
    val numbered = episodes(show.id).filter { (it.kind as TitleKind.Episode).season != null }
    return numbered.groupBy { (it.kind as TitleKind.Episode).season ?: 0 }.seasons(show)
}

/** The seasons of [show], from its episodes by season number. */
fun Map<Int, List<Title>>.seasons(show: Title): List<Title> =
    map { (number, episodes) ->
        Title(
            "${show.id}:$number",
            if (number == 0) "Specials" else "Season $number",
            0,
            0,
            TitleKind.Season(show.name, number, show.id),
            logo = show.logo,
            watched = episodes.all { it.watched },
        )
    }

/** The playback journal serialises each write with sync. A failed copy keeps its own pending bookmark. */
fun Jellyfin.setWatched(
    title: Title,
    watched: Boolean,
    changeWatched: (Boolean, () -> List<String>) -> Unit,
) {
    checkViewer()
    val targets =
        when (val kind = title.kind) {
            is TitleKind.Show -> {
                watchEpisodes(title.id, title.name, null)
            }

            is TitleKind.Season -> {
                watchEpisodes(kind.showTitleId, kind.show, requireNotNull(kind.index))
            }

            is TitleKind.Movie, is TitleKind.Episode -> {
                val item = get("Items/${title.id}")
                check(item.text("Type") in setOf("Movie", "Video", "Episode"))
                val current = combinedDetails(item)
                check(current.title.id == title.id && current.title.kind == kind && current.title.name == title.name)
                current.copies.ifEmpty { listOf(current.title) }
            }

            else -> {
                error("Not a watched title")
            }
        }
    check(targets.isNotEmpty())
    for (target in targets) {
        changeWatched(watched) {
            markPlayed(target.id, watched)
            listOf(target.id)
        }
    }
}

private fun Jellyfin.checkShow(
    id: String,
    name: String,
) {
    val current = progressTitle(id)
    check(current.kind is TitleKind.Show && current.name == name)
}

// A season write can succeed while individual episode reads still return their old progress.
// Use the visible episode IDs, including distinct copies, and only acknowledge each accepted write.
private fun Jellyfin.watchEpisodes(
    show: String,
    name: String,
    season: Int?,
): List<Title> {
    checkShow(show, name)
    val shows = currentSeries(listOf(show))[show] ?: listOf(show)
    return shows
        .asSequence()
        .flatMap { id ->
            if (id != show) check(progressTitle(id).kind is TitleKind.Show)
            items("Shows/$id/Episodes", "isMissing" to "false")
        }.filter { it.text("Type") == "Episode" }
        // Details lists an episode without a season under Specials.
        .filter { season == null || (it.text("ParentIndexNumber") ?: "0") == season.toString() }
        .distinctBy { it.required("Id") }
        .map { it.title() }
        .toList()
}
