package com.sammykins.player.plex

import com.sammykins.player.model.GroupChoices
import com.sammykins.player.model.GroupEdit
import com.sammykins.player.model.GroupEditor
import com.sammykins.player.model.GroupEntry
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.moves
import kotlinx.serialization.json.JsonObject

/** A playlist belongs to its viewer. A collection belongs to everyone, so only the server's owner can change it. */
internal class PlexGroups(
    private val server: PlexServer,
) : GroupEditor {
    private val Title.isPlaylist get() = kind is TitleKind.Playlist
    private val Title.path get() = if (isPlaylist) "playlists/$id" else "library/collections/$id"

    private fun url(
        path: String,
        vararg query: Pair<String, String>,
    ) = server.base
        .newBuilder()
        .addPathSegments(path)
        .apply { for ((name, value) in query) addQueryParameter(name, value) }
        .build()

    private fun uri(id: String) =
        "server://${server.identifier}/com.plexapp.plugins.library/library/metadata/${id.toLong()}"

    /** This title and its copies, by the library each is in. A collection only holds titles from its own library. */
    private fun sections(title: Title): Map<String, JsonObject> =
        server
            .currentCopies(
                server.metadata(title.id).single(),
            ).reversed()
            .associateBy { it.required("librarySectionID") }

    override fun choices(title: Title): GroupChoices {
        val playlists =
            server
                .container(url("playlists", "playlistType" to "video", "smart" to "0"))
                .rows("Metadata")
                .filter { it.editable }
                .map { it.title() }
        val type = title.kind.collectionType
        if (!server.owned || type == null) return GroupChoices(playlists, null)
        val collections =
            sections(title)
                .keys
                .flatMap { server.container(url("library/sections/$it/collections")).rows("Metadata") }
                // Plex keeps an empty collection for each one it matched, often most of them.
                .filter { it.editable && it.text("subtype") == type.first && it.text("childCount") != "0" }
                .map { it.title() }
        return GroupChoices(playlists, collections)
    }

    override fun create(
        name: String,
        title: Title,
        playlist: Boolean,
    ): Title {
        val url =
            if (playlist) {
                url("playlists", "type" to "video", "title" to name, "smart" to "0", "uri" to uri(title.id))
            } else {
                url(
                    "library/collections",
                    "type" to requireNotNull(title.kind.collectionType).second,
                    "title" to name,
                    "smart" to "0",
                    "sectionId" to server.metadata(title.id).single().required("librarySectionID"),
                    "uri" to uri(title.id),
                )
            }
        return server
            .container(url, "POST")
            .rows("Metadata")
            .single()
            .title()
            .also { server.forgetCollections() }
    }

    override fun add(
        title: Title,
        group: Title,
    ) {
        val id =
            if (group.isPlaylist) {
                title.id
            } else {
                val section = server.metadata(group.id).single().required("librarySectionID")
                sections(title).getValue(section).required("ratingKey")
            }
        server.send("PUT", url("${group.path}/items", "uri" to uri(id)))
        server.forgetCollections()
    }

    private fun entries(group: Title) = server.groupRows(group.id, group.isPlaylist)

    private fun JsonObject.entry(group: Title) = required(if (group.isPlaylist) "playlistItemID" else "ratingKey")

    override fun read(group: Title) =
        GroupEdit(entries(group).map { GroupEntry(it.entry(group), it.title()) }, ordered = true, deletable = true)

    override fun arrange(
        group: Title,
        order: List<String>,
    ) {
        if (!group.isPlaylist && server.metadata(group.id).single().text("collectionSort") != CUSTOM_ORDER) {
            // Plex remembers another order for this setting, so the moves start from that one.
            server.send("PUT", url("library/metadata/${group.id}/prefs", "collectionSort" to CUSTOM_ORDER))
        }
        for ((entry, after) in moves(entries(group).map { it.entry(group) }, order)) {
            val place = if (after == null) emptyArray() else arrayOf("after" to after)
            server.send("PUT", url("${group.path}/items/$entry/move", *place))
        }
    }

    override fun remove(
        group: Title,
        entry: String,
    ) {
        server.send("DELETE", url("${group.path}/items/$entry"))
        server.forgetCollections()
    }

    override fun delete(group: Title) {
        server.send("DELETE", url(group.path))
        server.forgetCollections()
    }
}

private const val CUSTOM_ORDER = "2"

/** Plex's name and number for what a collection holds. */
private val TitleKind.collectionType: Pair<String, String>?
    get() =
        when (this) {
            is TitleKind.Movie -> "movie" to "1"
            is TitleKind.Show -> "show" to "2"
            else -> null
        }

/** Plex fills a smart playlist or collection by its own rules, and another viewer's playlist can’t be changed. */
internal val JsonObject.editable get() = !flag("smart") && !flag("readOnly")
