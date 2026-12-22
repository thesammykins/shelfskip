package com.sammykins.player.plex

import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.SectionKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** One viewer's connection to one machine. Cache only order, never access or library metadata. */
internal class LibraryFavourites(
    private val fetch: () -> List<String>?,
) {
    @Volatile private var last: List<String>? = null
    private var pending: Deferred<Unit>? = null

    // The bounded HTTP call can finish after the local listing. Share it across overlapping refreshes.
    @Synchronized
    fun refresh(): Deferred<Unit> =
        pending?.takeIf { it.isActive } ?: CoroutineScope(Dispatchers.IO)
            .async {
                val ids = fetch()
                if (ids != null) last = ids
            }.also { pending = it }

    suspend fun order(refresh: Deferred<Unit>): List<String> {
        // Give the first account read a little longer. A warm refresh only needs a fast reply.
        withTimeoutOrNull(if (last == null) 300L else 20L) { refresh.await() }
        return last.orEmpty()
    }
}

/** This is a shared Plex account setting, not a PMS endpoint or a device's sidebar pins. */
internal fun PlexAccount.favouriteLibraries(
    device: PlexDevice,
    machine: String,
): List<String>? =
    try {
        withCredential { token ->
            val request =
                Request
                    .Builder()
                    .url("https://clients.plex.tv/api/v2/user/settings?key=favoriteLibraries&sharedSettings=1")
                    .deviceHeaders(device.identifier)
                    .header("X-Plex-Token", token)
                    .build()
            val call = device.http.newCall(request)
            call.timeout().timeout(2, TimeUnit.SECONDS)
            val settings = call.read() as? JsonObject
            val libraries = settings?.get("libraries") as? JsonArray ?: return@withCredential null
            libraries.mapNotNull {
                val row = it as? JsonObject ?: return@mapNotNull null
                if ((row["serverId"] as? JsonPrimitive)?.contentOrNull != machine) return@mapNotNull null
                val key = (row["key"] as? JsonPrimitive)?.contentOrNull
                val id =
                    (row["librarySectionID"] as? JsonPrimitive)?.contentOrNull
                        ?: key?.removePrefix("/library/sections/") ?: return@mapNotNull null
                if ((id.toIntOrNull() ?: 0) <= 0) return@mapNotNull null
                id.takeIf { key == null || key == "/library/sections/$id" }
            }
        }
    } catch (_: IOException) {
        // Only a successful empty list clears the viewer's favourites.
        null
    }

internal fun List<LibrarySection>.inBrowseOrder(favourites: List<String>): List<LibrarySection> {
    val available = filter { it.kind == SectionKind.Movies || it.kind == SectionKind.Shows }.associateBy { it.id }
    val first = favourites.distinct().mapNotNull(available::get)
    val groups =
        available.values.groupBy { it.kind }.map { (kind, sections) ->
            sections.singleOrNull() ?: run {
                val name = if (kind == SectionKind.Movies) "Movies" else "TV Shows"
                LibrarySection("merged:$kind", if (first.any { it.kind == kind }) "All $name" else name, kind)
            }
        }
    return first + groups.filterNot { it in first }
}
