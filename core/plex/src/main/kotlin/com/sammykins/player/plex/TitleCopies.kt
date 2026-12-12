package com.sammykins.player.plex

import com.sammykins.player.model.Title
import kotlinx.serialization.json.JsonObject

private val copyKinds = setOf("movie", "show", "season", "episode")
private val providers = setOf("plex", "imdb", "tmdb", "tvdb")

/** Keep the namespaces: a TMDB film and TV series can have the same numeric ID. */
internal fun JsonObject.identities(): List<String> {
    val kind = text("type")?.takeIf { it in copyKinds } ?: return emptyList()
    return (listOfNotNull(text("guid")) + rows("Guid").mapNotNull { it.text("id") })
        .filter { id ->
            id.substringBefore("://") in providers &&
                id.substringAfter("://", "").isNotBlank()
        }.map { "$kind:$it" }
}

/** Union overlapping sets, including a later record that bridges two earlier groups. */
internal fun List<JsonObject>.copyGroups(canonicalId: (String) -> String = { it }): List<List<JsonObject>> {
    val parent = IntArray(size) { it }

    fun root(index: Int): Int {
        var i = index
        while (parent[i] != i) {
            parent[i] = parent[parent[i]]
            i = parent[i]
        }
        return i
    }
    val seen = mutableMapOf<String, Int>()
    forEachIndexed { i, row ->
        val id = canonicalId(requireNotNull(row.text("ratingKey")))
        for (key in row.identities() + "local:$id") {
            seen.putIfAbsent(key, i)?.let { parent[root(i)] = root(it) }
        }
    }
    return indices.groupBy(::root, ::get).values.map { group ->
        if (group.size == 1) group else group.distinctBy { it.text("ratingKey") }
    }
}

private val viewingOrder = compareBy<Title>({ it.lastViewedAtMs ?: 0L }, { it.offsetMs })

internal fun List<JsonObject>.mergedTitle(): Title {
    val title = first().title()
    if (size == 1 && title.offsetMs <= title.durationMs) return title
    var latest = title
    for (i in 1 until size) latest = maxOf(latest, this[i].title(), viewingOrder)
    return title.copy(
        offsetMs = latest.offsetMs.coerceAtMost(title.durationMs),
        watched = latest.watched,
        lastViewedAtMs = latest.lastViewedAtMs,
    )
}
