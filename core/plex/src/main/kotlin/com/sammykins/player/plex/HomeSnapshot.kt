package com.sammykins.player.plex

import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Hub
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** A complete last-good Home response, with no credentials or playable URLs. */
class HomeSnapshot private constructor(
    private val data: Stored,
) {
    private val origin = requireNotNull(data.origin.toHttpUrlOrNull())
    val storageId: String get() = data.storageId

    init {
        require(
            origin.isHttps && origin ==
                origin
                    .newBuilder()
                    .encodedPath("/")
                    .query(null)
                    .fragment(null)
                    .build(),
        )
        require(origin.username.isEmpty() && origin.password.isEmpty())
    }

    val hubs: List<Hub> =
        data.rows.mapNotNull { row ->
            val titles = row.titles.copyGroups().map { it.mergedTitle() }
            Hub(row.id, row.name, titles).takeIf { titles.isNotEmpty() }
        }

    private val artworkScope = artworkScope(storageId)

    fun artworkUrl(
        artwork: Artwork,
        width: Int,
        height: Int,
    ): HttpUrl = origin.artworkUrl(artwork, width, height, artworkScope)

    /** Replace only after encoding succeeds. A failed write leaves the existing snapshot available. */
    fun save(file: File) {
        val contents = json.encodeToString(data)
        if (contents.encodeToByteArray().size > MAX_BYTES) return
        val target = file.absoluteFile.toPath()
        val temp = Files.createTempFile(target.parent, "home-", ".tmp")
        try {
            temp.toFile().writeText(contents)
            Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    @Serializable
    private data class Stored(
        val storageId: String,
        val origin: String,
        val rows: List<Row>,
    )

    @Serializable
    private data class Row(
        val id: String,
        val name: String,
        val titles: List<JsonObject>,
    )

    companion object {
        private const val MAX_BYTES = 1024 * 1024

        fun read(
            file: File,
            storageId: String,
        ): HomeSnapshot? =
            try {
                if (file.length() !in 1L..MAX_BYTES.toLong()) {
                    null
                } else {
                    json
                        .decodeFromString<Stored>(
                            file.readText(),
                        ).takeIf { it.storageId == storageId }
                        ?.let(::HomeSnapshot)
                }
            } catch (_: Exception) {
                null // This cache is disposable. Sign-in and a fresh read still work.
            }

        internal fun from(
            storageId: String,
            base: HttpUrl,
            continuing: List<JsonObject>,
            promoted: List<JsonObject>,
        ): HomeSnapshot {
            val shelves =
                listOf(Row("continueWatching", "Continue Watching", continuing)) +
                    promoted.mapNotNull {
                        val id = it.text("hubIdentifier") ?: it.text("key").orEmpty()
                        if ("continue" in id.lowercase() || "ondeck" in id.lowercase()) {
                            null
                        } else {
                            Row(id, it.text("title").orEmpty(), it.rows("Metadata"))
                        }
                    }
            val origin =
                base
                    .newBuilder()
                    .username("")
                    .password("")
                    .encodedPath("/")
                    .query(null)
                    .fragment(null)
                    .build()
            return HomeSnapshot(
                Stored(storageId, origin.toString(), shelves.map { it.copy(titles = it.titles.map(::cardFields)) }),
            )
        }

        private val fields =
            setOf(
                "ratingKey",
                "title",
                "type",
                "guid",
                "Guid",
                "duration",
                "viewOffset",
                "year",
                "summary",
                "thumb",
                "art",
                "composite",
                "grandparentThumb",
                "grandparentArt",
                "grandparentTitle",
                "grandparentGuid",
                "grandparentRatingKey",
                "parentThumb",
                "parentTitle",
                "parentRatingKey",
                "parentIndex",
                "index",
                "childCount",
                "playlistType",
                "leafCount",
                "viewedLeafCount",
                "viewCount",
                "lastViewedAt",
            )

        private fun cardFields(row: JsonObject): JsonObject = JsonObject(row.filterKeys { it in fields })
    }
}

/** The fragment separates Coil entries by viewer without sending a viewer ID to Plex. */
internal fun artworkScope(storageId: String) =
    java.util.UUID
        .nameUUIDFromBytes(storageId.toByteArray())
        .toString()

internal fun HttpUrl.artworkUrl(
    artwork: Artwork,
    width: Int,
    height: Int,
    scope: String,
): HttpUrl {
    require((artwork.path.startsWith("/") || artwork.path.startsWith("https://")) && width > 0 && height > 0)
    return newBuilder()
        .encodedPath("/photo/:/transcode")
        .fragment(scope)
        .addQueryParameter("url", artwork.path)
        .addQueryParameter("width", width.toString())
        .addQueryParameter("height", height.toString())
        .addQueryParameter("minSize", "1")
        .addQueryParameter("upscale", "1")
        .build()
}
