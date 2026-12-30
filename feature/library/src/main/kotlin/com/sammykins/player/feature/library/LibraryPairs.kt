package com.sammykins.player.feature.library

import android.content.Context
import androidx.core.content.edit
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.SectionKind
import org.json.JSONArray
import org.json.JSONObject

enum class PreferredCopy(
    val label: String,
) {
    Best("Best playable copy"),
    Plex("Plex"),
    Jellyfin("Jellyfin"),
}

data class LibraryPair(
    val plex: LibrarySection,
    val jellyfin: LibrarySection,
    val preferred: PreferredCopy,
) {
    init {
        require(plex.kind == jellyfin.kind && plex.kind in setOf(SectionKind.Movies, SectionKind.Shows))
        require(plex.id.isNotBlank() && jellyfin.id.isNotBlank())
    }
}

/** Both storage IDs already identify a specific viewer and server. No credentials are stored here. */
data class LibraryPairs(
    val plex: String,
    val jellyfin: String,
    val pairs: List<LibraryPair>,
) {
    init {
        require(plex.isNotBlank() && jellyfin.isNotBlank() && pairs.isNotEmpty())
        require(pairs.distinctBy { it.plex.id }.size == pairs.size)
        require(pairs.distinctBy { it.jellyfin.id }.size == pairs.size)
    }
}

class LibraryPairStore(
    context: Context,
) {
    private val preferences = context.getSharedPreferences("library-pairs", Context.MODE_PRIVATE)

    fun read(primary: String): LibraryPairs? =
        preferences.getString(primary, null)?.let { value ->
            runCatching {
                val saved = JSONObject(value)
                val rows = saved.getJSONArray("pairs")
                val pairs =
                    List(rows.length()) { index ->
                        val row = rows.getJSONObject(index)
                        val kind = SectionKind.valueOf(row.getString("kind"))
                        LibraryPair(
                            LibrarySection(row.getString("plex"), row.getString("plexName"), kind),
                            LibrarySection(row.getString("jellyfin"), row.getString("jellyfinName"), kind),
                            PreferredCopy.valueOf(row.getString("preferred")),
                        )
                    }
                LibraryPairs(saved.getString("plex"), saved.getString("jellyfin"), pairs)
                    .takeIf { primary == it.plex || primary == it.jellyfin }
            }.getOrNull()
        }

    fun write(
        primary: String,
        pairing: LibraryPairs?,
    ) {
        require(pairing == null || primary == pairing.plex || primary == pairing.jellyfin)
        // Kept under both servers, so it follows a switch between them. Retire the pairs this one replaces.
        val replaced =
            listOfNotNull(primary, pairing?.plex, pairing?.jellyfin)
                .mapNotNull(::read)
                .flatMap { old ->
                    listOf(old.plex, old.jellyfin).filter { key ->
                        read(key)?.let { it.plex == old.plex && it.jellyfin == old.jellyfin } == true
                    }
                }
        preferences.edit {
            replaced.forEach(::remove)
            if (pairing != null) {
                val rows = JSONArray()
                pairing.pairs.forEach {
                    rows.put(
                        JSONObject()
                            .put("kind", it.plex.kind.name)
                            .put("plex", it.plex.id)
                            .put("plexName", it.plex.name)
                            .put("jellyfin", it.jellyfin.id)
                            .put("jellyfinName", it.jellyfin.name)
                            .put("preferred", it.preferred.name),
                    )
                }
                val saved =
                    JSONObject()
                        .put("plex", pairing.plex)
                        .put("jellyfin", pairing.jellyfin)
                        .put("pairs", rows)
                        .toString()
                putString(pairing.plex, saved)
                putString(pairing.jellyfin, saved)
            }
        }
    }
}
