package com.sammykins.player.jellyfin

import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.copyGroups
import kotlinx.serialization.json.JsonObject

private val providers = setOf("tvdb", "tmdb", "imdb")

/**
 * The episode a show's page offers, from all its episodes in order: the one viewed last while it is still in progress,
 * else the first unwatched one from there on, else one skipped earlier. A show never started, or finished, offers its
 * first. Specials come up only when one is in progress.
 */
fun List<Title>.upNext(): Title? {
    // Marking a whole season can give its episodes one date, so the later of two counts.
    fun List<Title>.latest() =
        withIndex()
            .filter { (_, it) -> it.watched || it.offsetMs > 0 || it.lastViewedAtMs != null }
            .maxWithOrNull(compareBy({ it.value.lastViewedAtMs ?: 0L }, { it.index }))
    latest()?.value?.takeIf { it.offsetMs in 1 until it.durationMs }?.let { return it }
    val regular = filter { (it.kind as TitleKind.Episode).season != 0 }.ifEmpty { this }.withoutCoveredEpisodes()
    return regular.drop(regular.latest()?.index ?: 0).firstOrNull { !it.watched }
        ?: regular.firstOrNull { !it.watched }
        ?: regular.firstOrNull()
}

/** Only for automatic selection within one show. Leave the separate files and their play counts alone. */
private fun List<Title>.withoutCoveredEpisodes(): List<Title> {
    val finished =
        mapNotNull { title ->
            val file = title.kind as TitleKind.Episode
            val season = file.season ?: return@mapNotNull null
            val start = file.episode ?: return@mapNotNull null
            val end = file.episodeEnd ?: return@mapNotNull null
            if (title.watched) season to start..end else null
        }
    if (finished.isEmpty()) return this
    return filterNot { title ->
        val file = title.kind as TitleKind.Episode
        val start = file.episode ?: return@filterNot false
        !title.watched &&
            finished.any { (season, range) ->
                season == file.season && start in range && (file.episodeEnd ?: start) <= range.last
            }
    }
}

internal fun JsonObject.providers(): Map<String, String> {
    val ids = this["ProviderIds"] as? JsonObject ?: return emptyMap()
    return ids.keys
        .mapNotNull { key ->
            val provider = key.lowercase()
            val id = ids.text(key)?.trim()?.lowercase() ?: return@mapNotNull null
            if (provider !in providers ||
                id.removePrefix("tt").toLongOrNull()?.let { it > 0 } != true
            ) {
                return@mapNotNull null
            }
            provider to id
        }.toMap()
}

private fun List<JsonObject>.conflict() =
    map { it.providers() }.let { ids ->
        providers.any { provider -> ids.mapNotNull { it[provider] }.distinct().size > 1 }
    }

/** A name, even with a year, isn't proof. Reject ambiguous links rather than bridging remakes. */
internal fun List<JsonObject>.copyLinks(): Map<String, List<String>> {
    val groups = copyGroups({ it.required("Id") }, { row -> row.providers().map { (key, id) -> "$key:$id" } })
    val result = mutableMapOf<String, List<String>>()
    for (group in groups) {
        if (group.size < 2 || group.conflict()) continue
        val ids = group.map { it.required("Id") }
        for (copy in ids) result[copy] = ids
    }
    return result
}

private fun JsonObject.slot(series: Map<String, List<String>>): String? {
    if (text("Type") != "Episode") return null
    val show = text("SeriesId") ?: return null
    val group = series[show]?.first() ?: return null
    val season = text("ParentIndexNumber")?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
    val number = text("IndexNumber")?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
    return "$group:$season:$number:${text("IndexNumberEnd") ?: number}"
}

/** [series] and [films] link the IDs of matched copies. A film needs no season or number to match. */
internal fun List<JsonObject>.episodeGroups(
    series: Map<String, List<String>>,
    films: Map<String, List<String>> = emptyMap(),
): List<List<JsonObject>> =
    distinctBy { it.required("Id") }
        .groupBy { row ->
            val id = row.required("Id")
            films[id]?.let { "film:${it.first()}" } ?: row.slot(series) ?: "item:$id"
        }.flatMap { (key, rows) ->
            val episodes = rows.size > 1 && !key.startsWith("film:")
            if (episodes && (rows.distinctBy { it.text("SeriesId") }.size != rows.size || rows.conflict())) {
                rows.map { listOf(it) }
            } else {
                listOf(rows)
            }
        }
