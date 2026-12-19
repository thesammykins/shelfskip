package com.sammykins.player.jellyfin

import com.sammykins.player.model.Artwork
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.SectionKind
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class JellyfinError(
    val status: Int,
) : IOException("Jellyfin returned HTTP $status")

data class TitlePage(
    val titles: List<Title>,
    val nextIndex: Int?,
)

private val client = OkHttpClient.Builder().followRedirects(false).build()

private class Connection(
    val base: HttpUrl,
    device: String,
    token: String? = null,
) {
    private val header =
        buildString {
            append("MediaBrowser Client=\"Shelfskip\", Device=\"Android\", DeviceId=\"$device\", Version=\"1\"")
            if (token != null) append(", Token=\"$token\"")
        }

    fun owns(url: HttpUrl) =
        url.scheme == base.scheme && url.host == base.host && url.port == base.port &&
            url.encodedPath.startsWith(base.encodedPath)

    val calls: Call.Factory =
        client
            .newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                if (!owns(request.url)) throw IOException("Unexpected Jellyfin origin")
                chain.proceed(request.newBuilder().header("Authorization", header).build())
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
            if (!it.isSuccessful) throw JellyfinError(it.code)
            if (it.code == 204) JsonObject(emptyMap()) else Json.parseToJsonElement(it.body.string()).jsonObject
        }
    }
}

/** A saved login is an authenticated, encrypted blob. No token goes into a route, cache key or stream URL. */
class Jellyfin private constructor(
    private val login: JsonObject,
) {
    private val connection =
        Connection(login.required("address").toHttpUrl(), login.required("device"), login.required("token"))
    private val user = login.required("user")
    val storageId = "jellyfin_${login.required("server")}_$user"
    val serverName = login.required("serverName")
    val userName = login.required("name")
    val calls get() = connection.calls

    class SignIn(
        address: String,
    ) {
        private val device = UUID.randomUUID().toString()
        private val initial: Connection
        private val info: JsonObject
        private val identifier = Regex("[0-9a-fA-F-]{32,36}")

        init {
            val url = address.trim().toHttpUrl()
            require(url.username.isEmpty() && url.password.isEmpty() && url.query == null && url.fragment == null)
            val base = if (url.encodedPath.endsWith('/')) url else url.newBuilder().addPathSegment("").build()
            initial = Connection(base, device)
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

    fun details(id: String): TitleDetails = get("Items/$id").details()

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
