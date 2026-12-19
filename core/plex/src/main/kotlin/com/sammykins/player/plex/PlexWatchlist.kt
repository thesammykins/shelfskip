package com.sammykins.player.plex

import com.sammykins.player.model.Title
import com.sammykins.player.model.WatchlistId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

private val plexGuid = Regex("plex://(movie|show)/([a-f0-9]{24})")

internal fun JsonObject.watchlistId(): WatchlistId? {
    val match = plexGuid.matchEntire(text("guid") ?: return null) ?: return null
    return if (match.groupValues[1] == text("type")) WatchlistId(match.groupValues[2]) else null
}

/** Discover uses the member's account credential, never the authenticated server client. */
class PlexWatchlist internal constructor(
    private val device: PlexDevice,
    private val account: PlexAccount,
) {
    private val base = "https://discover.provider.plex.tv/".toHttpUrl()
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()

    private fun <T> execute(
        builder: Request.Builder,
        send: (Request) -> T,
    ): T =
        account.withCredential { token ->
            send(builder.deviceHeaders(device.identifier).header("X-Plex-Token", token).build())
        }

    private fun read(path: String): JsonObject =
        execute(Request.Builder().url(requireNotNull(base.resolve(path))), device.http::read)
            .jsonObject
            .getValue("MediaContainer")
            .jsonObject

    internal fun guids(): List<String> =
        buildList {
            var start = 0
            while (true) {
                val paging = "X-Plex-Container-Start=$start&X-Plex-Container-Size=100"
                val page = read("library/sections/watchlist/all?$paging")
                val rows = page.rows("Metadata")
                rows.filter { it.watchlistId() != null }.mapNotNullTo(this) { it.text("guid") }
                start += rows.size
                if (rows.isEmpty() || start >= (page.text("totalSize")?.toIntOrNull() ?: start)) break
            }
        }

    fun contains(id: WatchlistId): Boolean {
        val url =
            base
                .newBuilder()
                .addPathSegments("library/metadata")
                .addPathSegment(id.value)
                .addPathSegment("userState")
                .build()
        val state = read(url.encodedPath).rows("UserState").single()
        check(state.text("ratingKey") == id.value)
        return state.text("watchlistedAt") != null
    }

    fun set(
        id: WatchlistId,
        listed: Boolean,
    ) {
        val action = if (listed) "addToWatchlist" else "removeFromWatchlist"
        val url =
            base
                .newBuilder()
                .addPathSegments("actions/$action")
                .addQueryParameter("ratingKey", id.value)
                .build()
        try {
            execute(Request.Builder().url(url).put("".toRequestBody())) { request ->
                device.http.newCall(request).execute().use {
                    if (!it.isSuccessful) throw PlexHttpException(it.code)
                }
            }
            if (contains(id) != listed) throw IOException("Plex did not confirm the Watchlist change")
        } finally {
            // Discover may have applied the change even if the reply never arrived.
            revision.update { it + 1 }
        }
    }
}

private fun JsonObject.playable(): Boolean {
    if (watchlistId() == null) return false
    if (text("type") == "show") return (text("leafCount")?.toIntOrNull() ?: 0) > 0
    return rows("Media").any { media ->
        val part = media.rows("Part").singleOrNull() ?: return@any false
        !part.text("key").isNullOrBlank() &&
            listOf("exists", "accessible").none { part.text(it) in setOf("0", "false") }
    }
}

internal fun matchWatchlist(
    guids: List<String>,
    lookup: (String, List<String>) -> List<JsonObject>,
): List<Title> {
    val ordered = guids.distinct()
    val local =
        ordered
            .groupBy { if (it.startsWith("plex://movie/")) "1" else "2" }
            .flatMap { (type, ids) -> ids.chunked(50).flatMap { lookup(type, it) } }
            .filter { it.playable() }
            .groupBy { it.text("guid") }
    return ordered.mapNotNull { local[it]?.mergedTitle() }.distinctBy { it.id }
}
