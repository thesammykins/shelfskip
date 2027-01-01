package com.sammykins.player.plex

import com.sammykins.player.model.Artwork
import com.sammykins.player.model.DynamicRange
import com.sammykins.player.model.Hub
import com.sammykins.player.model.ResumePart
import com.sammykins.player.model.SizedArtwork
import com.sammykins.player.model.Title
import com.sammykins.player.model.VideoFormat
import com.sammykins.player.model.copyGroups
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest

internal val JsonObject.hubId: String get() = text("hubIdentifier") ?: text("key").orEmpty()

/** A complete last-good Home response, with no credentials or playable URLs. */
class HomeSnapshot private constructor(
    private val data: Stored,
) {
    private val origin = requireNotNull(data.origin.toHttpUrlOrNull())
    val storageId: String get() = data.storageId

    // A Continue Watching-only refresh must not renew old promoted rows.
    val usable: Boolean get() = System.currentTimeMillis() - data.fetchedAt in 0L..86_400_000L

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
            val titles =
                if (row.id ==
                    "continueWatching"
                ) {
                    continuingTitles(row.titles)
                } else {
                    row.titles.copyGroups().map { it.mergedTitle() }
                }
            Hub(row.id, row.name, titles, more = row.more).takeIf { titles.isNotEmpty() }
        }

    private val artworkScope = artworkScope(storageId)

    internal fun withContinuing(cards: List<JsonObject>): HomeSnapshot {
        val updated = Row("continueWatching", "Continue Watching", cards)
        return HomeSnapshot(data.copy(rows = listOf(updated) + data.rows.filterNot { it.id == updated.id }))
    }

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
        val fetchedAt: Long = 0,
    )

    @Serializable
    private data class Row(
        val id: String,
        val name: String,
        val titles: List<JsonObject>,
        val more: Boolean = false,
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
                        ?.let { if (it.fetchedAt == 0L) it.copy(fetchedAt = file.lastModified()) else it }
                        ?.let(::HomeSnapshot)
                        ?.takeIf { it.usable }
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
                        val id = it.hubId
                        if ("continue" in id.lowercase() || "ondeck" in id.lowercase()) {
                            null
                        } else {
                            val titles = it.rows("Metadata").map(::cardFields)
                            Row(id, it.text("title").orEmpty(), titles, it.text("more") == "true")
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
                Stored(storageId, origin.toString(), shelves, System.currentTimeMillis()),
            )
        }

        private val fields =
            setOf(
                "ratingKey",
                "title",
                "type",
                "guid",
                "Guid",
                "editionTitle",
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
                "parentArt",
                "parentTitle",
                "parentRatingKey",
                "parentIndex",
                "index",
                "indexEnd",
                "childCount",
                "playlistType",
                "leafCount",
                "viewedLeafCount",
                "viewCount",
                "lastViewedAt",
            )

        private fun cardFields(row: JsonObject): JsonObject {
            val images =
                listOf("clearLogo", "snapshot").mapNotNull { type ->
                    row.artworkImage(type)?.let { JsonObject(it.filterKeys { key -> key == "type" || key == "url" }) }
                }
            val card = row.filterKeys { it in fields }
            return JsonObject(if (images.isEmpty()) card else card + ("Image" to JsonArray(images)))
        }

        /** Strip the part URL before either publishing the early shelf or persisting it. */
        internal fun resumeCard(
            row: JsonObject,
            copyOf: String?,
        ): JsonObject {
            val fields = cardFields(row)
            val card = if (copyOf == null) fields else JsonObject(fields + ("copyOf" to JsonPrimitive(copyOf)))
            val media = (row["Media"] as? JsonArray)?.singleOrNull() as? JsonObject ?: return card
            val part = (media["Part"] as? JsonArray)?.singleOrNull() as? JsonObject ?: return card
            val key = part.text("key")?.takeIf { it.isNotBlank() } ?: return card
            return JsonObject(
                card +
                    mapOf(
                        "partId" to JsonPrimitive(part.text("id")),
                        "size" to JsonPrimitive(part.text("size")),
                        "stamp" to
                            JsonPrimitive(MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).toHexString()),
                        "width" to JsonPrimitive(media.text("width")),
                        "height" to JsonPrimitive(media.text("height")),
                    ),
            )
        }

        internal fun continuingTitles(cards: List<JsonObject>): List<Title> {
            // copyGroups coalesces repeated keys, even if those rows list different parts.
            val counts = cards.groupingBy { it.text("ratingKey") }.eachCount()
            val groups =
                cards.copyGroups({ requireNotNull(it.text("ratingKey")) }, {
                    it.identities() + "home:${it.text("copyOf") ?: it.text("ratingKey")}"
                })
            return groups.map { group ->
                val title = group.mergedTitle()
                if (counts[title.id] != 1) return@map title
                val card = group.singleOrNull() ?: return@map title
                val id = card.text("partId")?.takeIf { it.isNotBlank() } ?: return@map title
                val size = card.text("size")?.toLongOrNull()?.takeIf { it > 0 } ?: return@map title
                val stamp = card.text("stamp")?.takeIf { it.length == 64 } ?: return@map title
                val width = card.text("width")?.toIntOrNull() ?: 0
                val height = card.text("height")?.toIntOrNull() ?: 0
                val resolution = VideoFormat(width, height, null, DynamicRange.Sdr).resolution
                title.copy(resumePart = ResumePart(id, size, stamp, resolution))
            }
        }
    }
}

/** The fragment separates Coil entries by viewer without sending a viewer ID to Plex. */
internal fun artworkScope(storageId: String) =
    java.util.UUID
        .nameUUIDFromBytes(storageId.toByteArray())
        .toString()

/**
 * Reads an [artworkUrl] back so the image loader can ask for the pixels a screen draws, as WebP. Null for
 * any other URL. Plex ignores the quality setting for WebP, so none is sent.
 */
fun plexSizedArtwork(url: HttpUrl): SizedArtwork? {
    if (url.encodedPath != "/photo/:/transcode") return null
    val width = url.queryParameter("width")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
    val height = url.queryParameter("height")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
    return SizedArtwork(width, height) { size ->
        url
            .newBuilder()
            .setQueryParameter("width", size.toString())
            .setQueryParameter("height", (size * height / width).toString())
            .setQueryParameter("upscale", "0")
            .setQueryParameter("format", "webp")
            .build()
            .toString()
    }
}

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
        // Pictures cover the size asked for and get cropped. A logo is shown whole, so it fits inside.
        .addQueryParameter("minSize", if ("/clearLogo/" in artwork.path) "0" else "1")
        .addQueryParameter("upscale", "1")
        .build()
}
