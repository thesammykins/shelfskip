package com.sammykins.player.jellyfin

import com.sammykins.player.model.GroupChoices
import com.sammykins.player.model.GroupEdit
import com.sammykins.player.model.GroupEditor
import com.sammykins.player.model.GroupEntry
import com.sammykins.player.model.SectionKind
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.moves
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Jellyfin's owner decides who can change collections. Each playlist lists its own editors. */
internal class JellyfinGroups(
    private val server: Jellyfin,
) : GroupEditor {
    private val Title.isPlaylist get() = kind is TitleKind.Playlist

    fun collects(): Boolean {
        val policy = server.get("Users/Me")["Policy"] as? JsonObject
        return policy?.text("IsAdministrator") == "true" || policy?.text("EnableCollectionManagement") == "true"
    }

    /** Jellyfin answers 403 or 404 for a playlist this viewer only sees. */
    fun edits(playlist: String): Boolean =
        try {
            server.get("Playlists/$playlist/Users/${server.user}").text("CanEdit") == "true"
        } catch (error: JellyfinError) {
            if (error.status !in setOf(403, 404)) throw error
            false
        }

    override fun choices(title: Title): GroupChoices =
        runBlocking(Dispatchers.IO) {
            val playlists =
                server.visibleGroups(SectionKind.Playlists).toList().map { it to async { edits(it.id) } }
            val collections =
                if (title.kind !is TitleKind.Episode && collects()) {
                    server.visibleGroups(SectionKind.Collections).toList()
                } else {
                    null
                }
            GroupChoices(playlists.filter { (_, edits) -> edits.await() }.map { (playlist) -> playlist }, collections)
        }

    override fun create(
        name: String,
        title: Title,
        playlist: Boolean,
    ): Title {
        val id =
            if (playlist) {
                server.post(
                    "Playlists",
                    buildJsonObject {
                        put("Name", name)
                        put("Ids", JsonArray(listOf(JsonPrimitive(title.id))))
                        put("UserId", server.user)
                        put("MediaType", "Video")
                        // Jellyfin otherwise shows a new playlist to every viewer.
                        put("IsPublic", false)
                    },
                )
            } else {
                server.send("POST", "Collections", "name" to name, "ids" to title.id)
            }.required("Id")
        return Title(id, name, 0, 0, if (playlist) TitleKind.Playlist(1) else TitleKind.Collection(1))
    }

    override fun add(
        title: Title,
        group: Title,
    ) {
        if (group.isPlaylist) {
            server.send("POST", "Playlists/${group.id}/Items", "ids" to title.id, "userId" to server.user)
        } else {
            server.send("POST", "Collections/${group.id}/Items", "ids" to title.id)
        }
    }

    /** Jellyfin gives each repeat of a title the same entry, so they move and go together. */
    private fun entries(playlist: String) = server.items("Playlists/$playlist/Items").toList()

    override fun read(group: Title): GroupEdit {
        val visible = server.groupRows(group.id)
        val rows =
            if (group.isPlaylist) {
                val ids = visible.mapTo(mutableSetOf()) { it.required("Id") }
                entries(group.id).filter { it.required("Id") in ids }.distinctBy { it.entry }
            } else {
                visible
            }
        val entries = rows.map { GroupEntry(if (group.isPlaylist) it.entry else it.required("Id"), it.title()) }
        val deletable =
            group.isPlaylist &&
                server.get("Items/${group.id}").let {
                    it.text("Type") == "Playlist" && it.text("CanDelete") == "true"
                }
        return GroupEdit(entries, group.isPlaylist, deletable)
    }

    override fun arrange(
        group: Title,
        order: List<String>,
    ) {
        require(group.isPlaylist)
        val now = entries(group.id).mapTo(mutableListOf()) { it.entry }
        for ((entry, after) in moves(now.distinct(), order)) {
            now.remove(entry)
            val index = if (after == null) 0 else now.indexOf(after) + 1
            now.add(index, entry)
            server.send("POST", "Playlists/${group.id}/Items/$entry/Move/$index")
        }
    }

    override fun remove(
        group: Title,
        entry: String,
    ) {
        if (group.isPlaylist) {
            server.send("DELETE", "Playlists/${group.id}/Items", "entryIds" to entry)
        } else {
            server.send("DELETE", "Collections/${group.id}/Items", "ids" to entry)
        }
    }

    override fun delete(group: Title) {
        // Deleting a legacy BoxSet recursively deletes the films in its physical folder.
        require(group.isPlaylist)
        val type = server.get("Items/${group.id}").text("Type")
        check(type == "Playlist")
        server.send("DELETE", "Items/${group.id}")
    }
}

private val JsonObject.entry get() = required("PlaylistItemId")
