package com.sammykins.player.plex

import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

data class PlexFriend(
    val id: Long,
    val name: String,
)

class TogetherRoom internal constructor(
    val id: String,
    val title: String,
    val owner: Long,
    val users: List<PlexFriend>,
    internal val source: String,
    internal val host: String,
    internal val port: Int,
) {
    fun itemId(server: PlexServer): String? {
        val prefix = libraryPrefix(server)
        if (!source.startsWith(prefix)) return null
        return source.substring(prefix.length).takeIf { it.toLongOrNull() != null }
    }
}

internal fun libraryPrefix(server: PlexServer) =
    "server://${server.identifier}/com.plexapp.plugins.library/library/metadata/"

private fun JsonObject.field(key: String) =
    text(key)?.takeIf(String::isNotBlank) ?: throw IOException("Missing room field: $key")

private fun JsonObject.room(): TogetherRoom =
    TogetherRoom(
        field("id"),
        field("title"),
        field("createdBy").toLong(),
        rows("users").map { PlexFriend(it.field("id").toLong(), it.text("title") ?: it.field("username")) },
        field("sourceUri"),
        field("syncplayHost"),
        field("syncplayPort").toInt(),
    )

/** Plex's private service uses the current Home member's identity, not the server access token. */
class WatchTogether internal constructor(
    private val device: PlexDevice,
    private val account: PlexAccount,
) {
    private val base = "https://together.plex.tv/rooms".toHttpUrl()

    @Volatile private var member: Long? = null

    fun memberId(): Long? {
        val user = account.withCredential { device.call("user", token = it) }.jsonObject
        val features =
            user["subscription"]
                ?.jsonObject
                ?.get("features")
                ?.jsonArray
                .orEmpty()
        member = user.field("id").toLong().takeIf { JsonPrimitive("watch-together-20200520") in features }
        return member
    }

    private fun send(request: Request.Builder): JsonObject =
        account.withCredential { token ->
            val call = request.deviceHeaders(device.identifier).header("X-Plex-Token", token).build()
            device.http.newCall(call).execute().use { response ->
                if (!response.isSuccessful) throw PlexHttpException(response.code)
                val body = response.body.string()
                if (body.isBlank()) return@use JsonObject(emptyMap())
                json.parseToJsonElement(body).jsonObject
            }
        }

    private fun JsonObject.body() = toString().toRequestBody("application/json".toMediaType())

    fun friends(): List<PlexFriend> {
        val body =
            buildJsonObject {
                put(
                    "query",
                    "query AllFriends { allFriendsV2 { user { idRaw displayName username } } }",
                )
            }
        val result = send(Request.Builder().url("https://community.plex.tv/api").post(body.body()))
        val data = result["data"] as? JsonObject ?: throw IOException("Friends unavailable")
        return data
            .rows("allFriendsV2")
            .map { row ->
                val user = row.getValue("user").jsonObject
                PlexFriend(user.field("idRaw").toLong(), user.text("displayName") ?: user.field("username"))
            }.sortedBy { it.name.lowercase() }
    }

    fun rooms(): List<TogetherRoom> = send(Request.Builder().url(base)).rows("rooms").map { it.room() }

    fun create(
        server: PlexServer,
        title: Title,
        guests: Set<Long>,
    ): TogetherRoom {
        require(server.together === this && title.id.toLongOrNull() != null)
        require(title.kind is TitleKind.Movie || title.kind is TitleKind.Episode)
        val body =
            buildJsonObject {
                put("sourceUri", libraryPrefix(server) + title.id)
                put("title", title.name)
                putJsonArray("users") { guests.forEach { add(JsonPrimitive(it)) } }
            }
        return send(Request.Builder().url(base).post(body.body())).room()
    }

    fun invite(
        room: TogetherRoom,
        guests: Set<Long>,
    ) {
        val url =
            base
                .newBuilder()
                .addPathSegment(room.id)
                .addPathSegment("invite")
                .build()
        val body = buildJsonObject { putJsonArray("users") { guests.forEach { add(JsonPrimitive(it)) } } }
        send(Request.Builder().url(url).post(body.body()))
    }

    fun join(room: TogetherRoom): TogetherSession {
        val member = member ?: throw IOException("Watch Together unavailable")
        require(room.users.any { it.id == member })
        return TogetherSession(device, room, member)
    }

    fun remove(room: TogetherRoom) {
        send(Request.Builder().url(base.newBuilder().addPathSegment(room.id).build()).delete())
    }
}
