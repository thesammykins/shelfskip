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

private fun JsonObject.providers(): Map<String, String> {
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
internal fun List<JsonObject>.seriesCopies(): Map<String, List<String>> {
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

internal fun List<JsonObject>.episodeGroups(series: Map<String, List<String>>): List<List<JsonObject>> =
    distinctBy { it.required("Id") }.groupBy { it.slot(series) ?: "item:${it.required("Id")}" }.values.flatMap { rows ->
        if (rows.size > 1 && (rows.distinctBy { it.text("SeriesId") }.size != rows.size || rows.conflict())) {
            rows.map { listOf(it) }
        } else {
            listOf(rows)
        }
    }
