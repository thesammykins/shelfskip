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
    val films = copyIndex("Movie")
    if (films.isNotEmpty()) {
        return groupItems(
            id,
        ).distinctBy { films[it.required("Id")]?.first() ?: it.required("Id") }.size
    }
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

private fun Jellyfin.groupItems(id: String): List<JsonObject> =
    items("Items", "parentId" to id, "recursive" to "false", "fields" to "Overview,ProviderIds,RecursiveItemCount")
        .filter { it.text("Type") in videoTypes }
        .distinctBy { it.required("Id") }
        .toList()

/** Every item in a group, before a film's copies share a card. */
internal fun Jellyfin.groupRows(id: String): List<JsonObject> {
    visibleGroup(id)
    return groupItems(id)
}

fun Jellyfin.group(id: String): TitleGroup {
    val group = visibleGroup(id)
    val rows = groupItems(id)
    val cards = cards(rows)
    if (group.kind is TitleKind.Collection) {
        val titles = cards.map { (_, title) -> title }
        return TitleGroup(
            group.copy(kind = TitleKind.Collection(cards.size)),
            titles,
            editable =
                optionalCopy { groups.collects() } == true,
        )
    }
    val visible = rows.map { it.title() }.associateBy { it.id }
    val card = cards.flatMap { (ids, title) -> ids.map { it to title } }.toMap()

    // Playlist entries keep repeats but can include a film or episode outside this viewer's libraries.
    // Take only the order from that endpoint, never metadata or permission to open an item.
    val entries = items("Playlists/$id/Items").mapNotNull { visible[it.text("Id")] }.toList()
    // A card starts the queue at its own entry, so it keeps the ID of the first copy listed.
    val posters =
        entries
            .distinctBy { card.getValue(it.id).id }
            .map { card.getValue(it.id).copy(id = it.id, guid = it.guid) }
    val editable = optionalCopy { groups.edits(id) } == true
    return TitleGroup(group.copy(kind = TitleKind.Playlist(posters.size)), posters, entries, editable)
}

private val videoTypes = setOf("Movie", "Video", "Series", "Season", "Episode")
