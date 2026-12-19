package com.sammykins.player.jellyfin

import com.sammykins.player.model.Artwork
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.SectionKind
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.SocketFactory

class JellyfinError(
    val status: Int,
    val authentication: Boolean,
) : IOException("Jellyfin returned HTTP $status")

data class TitlePage(
    val titles: List<Title>,
    val nextIndex: Int?,
)

private val httpsClient = OkHttpClient()

private class Connection(
    address: ServerAddress,
    device: String,
    token: String? = null,
    network: OkHttpClient.Builder? = null,
) {
    val base = address.base
    private val header =
        buildString {
            append("MediaBrowser Client=\"Shelfskip\", Device=\"Android\", DeviceId=\"$device\", Version=\"1\"")
            if (token != null) append(", Token=\"$token\"")
        }

    fun owns(url: HttpUrl) =
        url.scheme == base.scheme && url.host == base.host && url.port == base.port &&
            url.encodedPath.startsWith(base.encodedPath)

    val calls: Call.Factory =
        (network ?: if (address.unencrypted) OkHttpClient.Builder() else httpsClient.newBuilder())
            .followRedirects(false)
            .addInterceptor { chain ->
                val request = chain.request()
                if (!owns(request.url)) throw IOException("Unexpected Jellyfin origin")
                val signed =
                    request
                        .newBuilder()
                        .removeHeader("Host")
                        .header("Authorization", header)
                        .build()
                chain
                    .proceed(signed)
                    .newBuilder()
                    .request(request)
                    .build()
            }.apply {
                if (address.unencrypted) routeToLan(address)
            }.build()

    fun url(
        path: String,
        vararg query: Pair<String, String?>,
    ): HttpUrl =
        base
            .newBuilder()
            .addPathSegments(path)
            .apply {
                for ((key, value) in query) if (value != null) addQueryParameter(key, value)
            }.build()

    fun request(
        url: HttpUrl,
        body: JsonObject? = null,
    ): JsonObject {
        val request = Request.Builder().url(url)
        if (body != null) request.post(body.toString().toRequestBody("application/json".toMediaType()))
        return calls.newCall(request.build()).execute().use {
            if (!it.isSuccessful) throw JellyfinError(it.code, url.encodedPath.endsWith("/Users/AuthenticateByName"))
            if (it.code == 204) JsonObject(emptyMap()) else Json.parseToJsonElement(it.body.string()).jsonObject
        }
    }
}

/** A saved login is an authenticated, encrypted blob. No token goes into a route, cache key or stream URL. */
class Jellyfin private constructor(
    private val login: JsonObject,
    network: OkHttpClient.Builder? = null,
) {
    private val connection =
        Connection(ServerAddress(login.required("address")), login.required("device"), login.required("token"), network)
    private val user = login.required("user")
    val storageId = "jellyfin_${login.required("server")}_$user"
    val serverName = login.required("serverName")
    val userName = login.required("name")
    val calls get() = connection.calls

    class SignIn(
        address: String,
        approvedHttp: ServerAddress? = null,
    ) {
        private val device = UUID.randomUUID().toString()
        private val initial: Connection
        private val info: JsonObject
        private val identifier = Regex("[0-9a-fA-F-]{32,36}")

        init {
            val target = ServerAddress(address)
            require(!target.unencrypted || target.base == approvedHttp?.base)
            initial = Connection(target, device)
            info = initial.request(initial.url("System/Info/Public"))
            require(info.required("Id").matches(identifier))
        }

        fun quickConnect(): QuickConnect {
            val result = initial.request(initial.url("QuickConnect/Initiate"), JsonObject(emptyMap()))
            return QuickConnect(result.required("Code"), result.required("Secret"))
        }

        inner class QuickConnect internal constructor(
            val code: String,
            private val secret: String,
        ) {
            fun poll(): Jellyfin? {
                val result = initial.request(initial.url("QuickConnect/Connect", "secret" to secret))
                if (result.text("Authenticated") != "true") return null
                return authenticate("AuthenticateWithQuickConnect", buildJsonObject { put("Secret", secret) })
            }
        }

        fun signIn(
            name: String,
            password: String,
        ) = authenticate(
            "AuthenticateByName",
            buildJsonObject {
                put("Username", name.trim())
                put("Pw", password)
            },
        )

        private fun authenticate(
            method: String,
            body: JsonObject,
        ): Jellyfin {
            val auth = initial.request(initial.url("Users/$method"), body)
            val viewer = auth.getValue("User").jsonObject
            require(auth.required("ServerId") == info.required("Id"))
            require(viewer.required("Id").matches(identifier))
            return Jellyfin(
                buildJsonObject {
                    put("address", initial.base.toString())
                    put("device", device)
                    put("server", info.required("Id"))
                    put("serverName", info.required("ServerName"))
                    put("user", viewer.required("Id"))
                    put("name", viewer.required("Name"))
                    put("token", auth.required("AccessToken"))
                },
            )
        }
    }

    companion object {
        fun restore(
            key: SecretKey,
            saved: ByteArray,
        ): Jellyfin {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, saved, 0, 12))
            val data = cipher.doFinal(saved, 12, saved.size - 12)
            return Jellyfin(Json.parseToJsonElement(data.decodeToString()).jsonObject)
        }
    }

    fun seal(key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        return cipher.iv + cipher.doFinal(login.toString().encodeToByteArray())
    }

    fun logout() {
        post("Sessions/Logout", JsonObject(emptyMap()))
    }

    internal fun post(
        path: String,
        body: JsonObject,
    ) = connection.request(connection.url(path), body)

    internal fun url(
        path: String,
        vararg query: Pair<String, String?>,
    ) = connection.url(path, *query)

    private fun get(
        path: String,
        vararg query: Pair<String, String?>,
    ) = connection.request(url(path, "userId" to user, *query))

    fun libraries(): List<LibrarySection> =
        get("UserViews")
            .rows("Items")
            .mapNotNull {
                val kind =
                    when (it.text("CollectionType")) {
                        "movies" -> SectionKind.Movies
                        "tvshows" -> SectionKind.Shows
                        null, "mixed", "homevideos" -> SectionKind.Other
                        else -> return@mapNotNull null
                    }
                LibrarySection(it.required("Id"), it.required("Name"), kind)
            }

    fun browse(
        library: LibrarySection,
        start: Int = 0,
    ) = page(library.id, null, start)

    fun search(
        query: String,
        start: Int = 0,
    ) = page(null, query.trim(), start)

    private fun page(
        parent: String?,
        search: String?,
        start: Int,
    ): TitlePage {
        val result =
            get(
                "Items",
                "parentId" to parent,
                "searchTerm" to search,
                "recursive" to "true",
                "includeItemTypes" to if (search == null) "Movie,Series,Video" else "Movie,Series,Episode,Video",
                "fields" to "Overview",
                "sortBy" to if (search == null) "SortName" else null,
                "startIndex" to start.toString(),
                "limit" to "60",
            )
        val items = result.rows("Items").map { it.title() }
        val next = start + items.size
        return TitlePage(
            items,
            next.takeIf { items.isNotEmpty() && next < result.required("TotalRecordCount").toInt() },
        )
    }

    fun resume() =
        get("UserItems/Resume", "mediaTypes" to "Video", "fields" to "Overview", "limit" to "30")
            .rows("Items")
            .map { it.title() }

    fun episodes(seriesId: String) =
        get("Shows/$seriesId/Episodes", "fields" to "Overview", "isMissing" to "false")
            .rows("Items")
            .map { it.title() }

    fun nextEpisode(title: Title): Title? {
        val episode = title.kind as? TitleKind.Episode ?: return null
        val show = episode.showId ?: return null
        val season = episode.season ?: return null
        val number = episode.episode ?: return null
        return episodes(show).firstOrNull { candidate ->
            val other = candidate.kind as? TitleKind.Episode ?: return@firstOrNull false
            other.showId == show &&
                (
                    (other.season == season && (other.episode ?: -1) > number) ||
                        (season > 0 && (other.season ?: -1) > season)
                )
        }
    }

    fun details(id: String): TitleDetails = get("Items/$id").details()

    fun onNetwork(
        socketFactory: SocketFactory,
        dns: Dns,
    ) = Jellyfin(
        login,
        OkHttpClient
            .Builder()
            .socketFactory(socketFactory)
            .dns(dns),
    )

    fun checkViewer() {
        if (connection.request(url("System/Info/Public")).required("Id") != login.required("server") ||
            connection.request(url("Users/Me")).required("Id") != user
        ) {
            throw JellyfinError(401, authentication = true)
        }
    }

    // The download endpoint takes an item, not a media source. Never substitute the stream URL.
    fun detailsWithDownload(id: String): Pair<TitleDetails, MediaPart?> {
        val item = get("Items/$id")
        val details = item.details()
        if (item.text("CanDownload") != "true" || item.text("Id") != id ||
            item.text("Type") !in setOf("Movie", "Episode") || (item.text("PartCount")?.toIntOrNull() ?: 1) > 1
        ) {
            return details to null
        }
        return details to
            details
                .versions
                .flatMap { it.parts }
                .singleOrNull { it.id == id && (it.size ?: 0) > 0 }
    }

    fun poster(title: Title): ByteArray? {
        val art = title.poster ?: return null
        val request = Request.Builder().url(artworkUrl(art, 360, 540)).build()
        return calls.newCall(request).execute().use {
            if (!it.isSuccessful || it.body.contentType()?.type != "image") {
                null
            } else {
                it.peekBody(1_048_577).bytes().takeIf { bytes -> bytes.size in 1..1_048_576 }
            }
        }
    }

    fun download(
        id: String,
        offset: Long,
    ): okhttp3.Response {
        val request = Request.Builder().url(url("Items/$id/Download")).header("Accept-Encoding", "identity")
        if (offset > 0) request.header("Range", "bytes=$offset-")
        return calls.newCall(request.build()).execute()
    }

    /** Write absolute user data, without creating a second live playback session on retry. */
    fun saveProgress(
        title: Title,
        offsetMs: Long,
        finishedPlayCount: Long?,
        atMs: Long,
    ) {
        connection.request(
            url("UserItems/${title.id}/UserData", "userId" to user),
            buildJsonObject {
                put("PlaybackPositionTicks", offsetMs * TICKS_PER_MS)
                put("LastPlayedDate", Instant.ofEpochMilli(atMs).toString())
                if (finishedPlayCount != null) {
                    put("Played", true)
                    put("PlayCount", finishedPlayCount)
                }
            },
        )
    }

    fun ownsArtwork(url: HttpUrl) = connection.owns(url) && url.fragment == storageId

    fun artworkUrl(
        artwork: Artwork,
        width: Int,
        height: Int,
    ): HttpUrl {
        val (id, type, tag) = artwork.path.split('/', limit = 3)
        return url(
            "Items/$id/Images/$type",
            "tag" to tag,
            "maxWidth" to width.toString(),
            "maxHeight" to height.toString(),
        ).newBuilder()
            .fragment(storageId)
            .build()
    }
}
