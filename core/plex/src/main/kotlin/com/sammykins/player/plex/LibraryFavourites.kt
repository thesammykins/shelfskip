package com.sammykins.player.plex

import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.SectionKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** This is a shared Plex account setting, not a PMS endpoint or a device's sidebar pins. */
internal fun PlexAccount.favouriteLibraries(
    device: PlexDevice,
    machine: String,
): List<String> =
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
            val libraries = settings?.get("libraries") as? JsonArray
            libraries.orEmpty().mapNotNull {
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
        // A local server remains browsable without access to Plex's cloud.
        emptyList()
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
