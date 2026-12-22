package com.sammykins.player.jellyfin

import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.SectionKind
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleGroup
import com.sammykins.player.model.TitleKind
import kotlinx.serialization.json.JsonObject

internal fun Jellyfin.items(
    path: String,
    vararg query: Pair<String, String?>,
): Sequence<JsonObject> =
    sequence {
        var offset = 0
        do {
            val result = get(path, *query, "startIndex" to offset.toString(), "limit" to "200")
            val rows = result.rows("Items")
            if (rows.isEmpty()) break
            yieldAll(rows)
            offset += rows.size
        } while (offset < result.required("TotalRecordCount").toInt())
    }

internal fun Jellyfin.groups(section: LibrarySection): Sequence<Title> {
    val playlists = section.kind == SectionKind.Playlists
    val type = if (playlists) "Playlist" else "BoxSet"
    return items(
        "Items",
        "parentId" to section.id,
        "includeItemTypes" to type,
        "recursive" to "true",
        "fields" to "Overview",
        "sortBy" to "SortName",
    ).filter { it.text("Type") == type && (!playlists || it.text("MediaType") == "Video") }
        .map { it.title() }
}

internal fun Jellyfin.visibleGroups(kind: SectionKind? = null): Sequence<Title> =
    browseSections()
        .asSequence()
        .filter { it.kind == SectionKind.Collections || it.kind == SectionKind.Playlists }
        .filter { kind == null || kind == it.kind }
        .flatMap { groups(it) }

// Both a direct lookup and its children can be readable for a box set outside the viewer's libraries.
private fun Jellyfin.visibleGroup(id: String): Title =
    visibleGroups().firstOrNull { it.id == id } ?: throw JellyfinError(404, false)

/** Count only the visible posters. Jellyfin's ChildCount includes repeats and even restricted episodes. */
fun Jellyfin.groupSize(id: String): Int {
    visibleGroup(id)
    return get(
        "Items",
        "parentId" to id,
        "recursive" to "false",
        "includeItemTypes" to videoTypes.joinToString(","),
        "limit" to "1",
        "enableImages" to "false",
        "enableUserData" to "false",
    ).required("TotalRecordCount").toInt()
}

fun Jellyfin.group(id: String): TitleGroup {
    val group = visibleGroup(id)
    val visible =
        items("Items", "parentId" to id, "recursive" to "false", "fields" to "Overview,ProviderIds")
            .filter { it.text("Type") in videoTypes }
            .map { it.title() }
            .associateBy { it.id }
    if (group.kind is TitleKind.Collection) {
        return TitleGroup(group.copy(kind = TitleKind.Collection(visible.size)), visible.values.toList())
    }

    // Playlist entries keep repeats but can include a film or episode outside this viewer's libraries.
    // Take only the order from that endpoint, never metadata or permission to open an item.
    val entries = items("Playlists/$id/Items").mapNotNull { visible[it.text("Id")] }.toList()
    val posters = entries.distinctBy { it.id }
    return TitleGroup(group.copy(kind = TitleKind.Playlist(posters.size)), posters, entries)
}

private val videoTypes = setOf("Movie", "Video", "Series", "Season", "Episode")
