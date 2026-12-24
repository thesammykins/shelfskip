package com.sammykins.player.plex

import com.sammykins.player.model.Title
import com.sammykins.player.model.copyGroups
import com.sammykins.player.model.mergedTitle
import kotlinx.serialization.json.JsonObject

private val copyKinds = setOf("movie", "show", "season", "episode")
private val providers = setOf("plex", "imdb", "tmdb", "tvdb")

/** Keep the namespaces: a TMDB film and TV series can have the same numeric ID. */
internal fun JsonObject.identities(): List<String> {
    val kind = text("type")?.takeIf { it in copyKinds } ?: return emptyList()
    val end = text("indexEnd")
    // A combined file can share its first episode's GUID. Scope every provider link before
    // joining copies, but keep single episodes matched across different numbering schemes.
    val scope =
        if (kind == "episode" && end != null && end != text("index")) {
            "range:${slot() ?: return emptyList()}"
        } else {
            // A film is one card, and its length tells its cuts apart. A show's editions can number episodes differently.
            val edition = if (kind == "movie") "" else text("editionTitle").orEmpty().trim().lowercase()
            "$kind:${edition.length}:$edition"
        }
    return (listOfNotNull(text("guid")) + rows("Guid").mapNotNull { it.text("id") })
        .filter { id ->
            id.substringBefore("://") in providers &&
                id.substringAfter("://", "").isNotBlank()
        }.map { "$scope:$it" }
}

internal fun List<JsonObject>.copyGroups(): List<List<JsonObject>> =
    copyGroups({ requireNotNull(it.text("ratingKey")) }, JsonObject::identities)

internal fun List<JsonObject>.mergedTitle(): Title = mergedTitle(JsonObject::title)

// Continue Watching mixes unrelated shows. Only look up shows when a local episode could
// match a card from another library, then apply the same ambiguity checks as Details.
internal fun List<JsonObject>.numberedCopies(showIndex: () -> Map<String, List<String>>): Map<String, String> {
    val episodes = filter { it.text("type") == "episode" && !it.text("grandparentRatingKey").isNullOrBlank() }
    val possible =
        episodes.groupBy { it.slot() }.any { (slot, rows) ->
            slot != null && rows.any { it.identities().isEmpty() } &&
                rows.distinctBy { it.text("grandparentRatingKey") }.size > 1
        }
    if (!possible) return emptyMap()
    val shows = showIndex()
    val families = episodes.groupBy { shows[it.text("grandparentRatingKey")]?.first() }
    return buildMap {
        for ((show, rows) in families) {
            if (show == null) continue
            for (group in rows.childGroups()) {
                if (group.size < 2 || group.distinctBy { it.text("grandparentRatingKey") }.size != group.size) continue
                val first = requireNotNull(group.first().text("ratingKey"))
                for (copy in group.drop(1)) put(requireNotNull(copy.text("ratingKey")), first)
            }
        }
    }
}

// Only for children of already matched parents. Different Plex agents can assign separate
// season GUIDs and leave episodes with nothing but a local file GUID.
internal fun List<JsonObject>.childGroups(): List<List<JsonObject>> =
    copyGroups()
        .groupBy { group -> group.map { it.slot() }.distinct().singleOrNull() }
        .flatMap { (slot, matches) ->
            if (slot == null || matches.size == 1) return@flatMap matches
            val rows = matches.flatten()
            val parents = rows.mapNotNull { it.text("parentRatingKey")?.takeIf(String::isNotBlank) }
            // Never use a local row to bridge two incompatible episode matches.
            val identified = matches.count { group -> group.any { it.identities().isNotEmpty() } }
            if (parents.distinct().size != rows.size || (slot.startsWith("episode:") && identified > 1)) {
                matches
            } else {
                listOf(rows)
            }
        }

private fun JsonObject.slot(): String? {
    val index = text("index")?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
    val edition = text("editionTitle").orEmpty().trim().lowercase()
    return when (text("type")) {
        "season" -> {
            "season:$index:$edition"
        }

        "episode" -> {
            val season = text("parentIndex")?.toIntOrNull()?.takeIf { it >= 0 } ?: return null
            "episode:$season:$index:${text("indexEnd") ?: index}:$edition"
        }

        else -> {
            null
        }
    }
}
