package com.sammykins.player.jellyfin

import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.copyGroups
import kotlinx.serialization.json.JsonObject

private val providers = setOf("tvdb", "tmdb", "imdb")

/** Only for automatic selection within one show. Leave the separate files and their play counts alone. */
fun List<Title>.withoutCoveredEpisodes(): List<Title> {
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
