package com.sammykins.player.jellyfin

import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Extra
import com.sammykins.player.model.ExtraKind
import com.sammykins.player.model.GroupEditor
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.SEARCH_GROUPS
import com.sammykins.player.model.SearchGroup
import com.sammykins.player.model.SearchResults
import com.sammykins.player.model.SectionKind
import com.sammykins.player.model.SizedArtwork
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.mergedTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.SocketFactory

class JellyfinError(
    val status: Int,
    val authentication: Boolean,
) : IOException("Jellyfin returned HTTP $status")

/** The request never left this device, so sending it again can't repeat its effect. */
internal class NotSent(
    cause: IOException,
) : IOException(cause)

/** Tags a request as another Jellyfin session of the same login. */
internal class SessionDevice(
    val id: String,
)

data class TitlePage(
    val titles: List<Title>,
    val nextIndex: Int?,
)

private val httpsClient = OkHttpClient()

private class Connection(
    address: ServerAddress,
    device: String,
    private val token: String? = null,
    network: OkHttpClient.Builder? = null,
) {
    val base = address.base

    private fun header(device: String) =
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
                        .header("Authorization", header(request.tag(SessionDevice::class)?.id ?: device))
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
        calls: Call.Factory = this.calls,
    ): JsonObject {
        val request = Request.Builder().url(url)
        if (body != null) request.post(body.toString().toRequestBody("application/json".toMediaType()))
        return request(request.build(), calls)
    }

    fun patient(seconds: Long): Call.Factory =
        (calls as OkHttpClient).newBuilder().readTimeout(seconds, TimeUnit.SECONDS).build()

    /** The pings stop a proxy closing a quiet socket. */
    fun socket(
        device: SessionDevice,
        listener: WebSocketListener,
    ): WebSocket =
        (calls as OkHttpClient)
            .newBuilder()
            .pingInterval(20, TimeUnit.SECONDS)
            .build()
            .newWebSocket(
                Request
                    .Builder()
                    .url(url("socket"))
                    .tag(SessionDevice::class, device)
                    .build(),
                listener,
            )

    /**
     * Post at most once, for a request that must not take effect twice. A new connection has to reach the server
     * first, so losing the network beforehand gives [NotSent]. Any other failure may have come after it arrived.
     */
    fun postOnce(
        url: HttpUrl,
        json: JsonObject,
        device: SessionDevice,
    ) {
        var sending = false
        val bytes = json.toString().encodeToByteArray()
        val body =
            object : RequestBody() {
                override fun contentType(): MediaType = "application/json".toMediaType()

                override fun contentLength() = bytes.size.toLong()

                override fun isOneShot() = true

                override fun writeTo(sink: BufferedSink) {
                    sink.write(bytes)
                }
            }
        val client =
            (calls as OkHttpClient)
                .newBuilder()
                .connectionPool(ConnectionPool(0, 1, TimeUnit.NANOSECONDS))
                .eventListener(
                    object : EventListener() {
                        // After a failure, don't let the system deliver the request once the network returns.
                        override fun connectionAcquired(
                            call: Call,
                            connection: okhttp3.Connection,
                        ) = connection.socket().setSoLinger(true, 0)

                        override fun requestHeadersStart(call: Call) {
                            sending = true
                        }
                    },
                ).build()
        try {
            client
                .newCall(
                    Request
                        .Builder()
                        .url(url)
                        .tag(SessionDevice::class, device)
                        .post(body)
                        .build(),
                ).execute()
                .use {
                    if (!it.isSuccessful) throw JellyfinError(it.code, false)
                }
        } catch (e: JellyfinError) {
            throw e
        } catch (e: IOException) {
            throw if (sending) e else NotSent(e)
        }
    }

    fun request(
        request: Request,
        calls: Call.Factory = this.calls,
    ): JsonObject = json(request, calls).jsonObject

    fun json(
        request: Request,
        calls: Call.Factory = this.calls,
    ): JsonElement =
        calls.newCall(request).execute().use {
            if (!it.isSuccessful) {
                throw JellyfinError(
                    it.code,
                    request.url.encodedPath.endsWith("/Users/AuthenticateByName"),
                )
            }
            if (it.code == 204) JsonObject(emptyMap()) else Json.parseToJsonElement(it.body.string())
        }
}

/** A saved login is an authenticated, encrypted blob. No token goes into a route, cache key or stream URL. */
class Jellyfin private constructor(
    private val login: JsonObject,
    network: OkHttpClient.Builder? = null,
) {
    private val connection =
        Connection(ServerAddress(login.required("address")), login.required("device"), login.required("token"), network)
    internal val user = login.required("user")
    internal val serverId = login.required("server")
    val storageId = "jellyfin_${serverId}_$user"
    val serverName = login.required("serverName")
    val userName = login.required("name")
    val calls get() = connection.calls

    internal fun patient(seconds: Long) = connection.patient(seconds)

    internal val groups = JellyfinGroups(this)
    val groupEditor: GroupEditor get() = groups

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
        vararg query: Pair<String, String>,
    ) = connection.request(connection.url(path, *query), body)

    /** Opening a tuner includes finding the signal and reading the stream, often longer than the usual 10 seconds. */
    internal fun openLiveStream(body: JsonObject) =
        connection.request(connection.url("LiveStreams/Open"), body, connection.patient(60))

    internal fun postOnce(
        path: String,
        body: JsonObject,
        device: SessionDevice,
    ) = connection.postOnce(connection.url(path), body, device)

    internal fun sessionDevice(playSession: String) = SessionDevice("${login.required("device")}-$playSession")

    fun syncPlay() = JellyfinSyncPlay(this, SessionDevice(login.required("device")))

    internal fun socket(
        device: SessionDevice,
        listener: WebSocketListener,
    ) = connection.socket(device, listener)

    /** One of this login's sessions, or null once Jellyfin has ended it. */
    internal fun session(device: SessionDevice): JsonObject? =
        calls.newCall(Request.Builder().url(url("Sessions", "deviceId" to device.id)).build()).execute().use {
            if (!it.isSuccessful) throw JellyfinError(it.code, false)
            try {
                Json
                    .parseToJsonElement(it.body.string())
                    .jsonArray
                    .firstOrNull()
                    ?.jsonObject
            } catch (e: IllegalArgumentException) {
                throw IOException(e)
            }
        }

    internal fun url(
        path: String,
        vararg query: Pair<String, String?>,
    ) = connection.url(path, *query)

    internal fun get(
        path: String,
        vararg query: Pair<String, String?>,
    ) = connection.request(url(path, "userId" to user, *query))

    /** For the few answers that are a bare list. */
    internal fun list(
        path: String,
        calls: Call.Factory = this.calls,
    ): List<JsonObject> {
        val request = Request.Builder().url(url(path, "userId" to user)).build()
        return connection.json(request, calls).jsonArray.map { it.jsonObject }
    }

    internal fun send(
        method: String,
        path: String,
        vararg query: Pair<String, String?>,
    ): JsonObject {
        val body = ByteArray(0).toRequestBody().takeIf { method != "DELETE" }
        return connection.request(
            Request
                .Builder()
                .url(url(path, *query))
                .method(method, body)
                .build(),
        )
    }

    internal fun markPlayed(
        id: String,
        watched: Boolean,
    ) {
        val result = send(if (watched) "POST" else "DELETE", "UserPlayedItems/$id", "userId" to user)
        check(result.text("Played") == watched.toString())
    }

    // Home opens individual titles. Only Library offers the group destinations.
    fun libraries(): List<LibrarySection> =
        browseSections().filterNot { it.kind == SectionKind.Collections || it.kind == SectionKind.Playlists }

    /** Every title in the viewer's libraries, for their artwork only. */
    fun artworkTitles(): List<Title> =
        libraries().flatMap { library ->
            val listing = LibraryListing(this, library)
            generateSequence(listing.page(limit = LARGE_PAGE)) { page ->
                page.nextIndex?.let { listing.page(it, limit = LARGE_PAGE) }
            }.flatMap { it.titles }
        }

    suspend fun search(
        query: String,
        start: Int = 0,
    ): SearchResults =
        coroutineScope {
            val groups = async(Dispatchers.IO) { if (start == 0) searchGroups(query.trim()) else emptyList() }
            val page = withContext(Dispatchers.IO) { searchTitles(query, start) }
            page.copy(groups = groups.await())
        }

    private fun searchTitles(
        query: String,
        start: Int,
    ): SearchResults {
        val result =
            get(
                "Items",
                "searchTerm" to query.trim(),
                "recursive" to "true",
                "includeItemTypes" to "Movie,Series,Episode,Video",
                "fields" to "Overview,ProviderIds",
                "startIndex" to start.toString(),
                "limit" to "60",
            )
        val rows = result.rows("Items")
        val items = groupedTitles(rows, search = true)
        val next = start + rows.size
        return SearchResults(
            items,
            next.takeIf { items.isNotEmpty() && next < result.required("TotalRecordCount").toInt() },
        )
    }

    /** Search still finds titles when this fails. */
    private suspend fun searchGroups(query: String): List<SearchGroup> =
        coroutineScope {
            val find = { path: String, kind: SearchGroup.Kind, more: Array<Pair<String, String?>> ->
                async(Dispatchers.IO) {
                    optionalCopy { get(path, "searchTerm" to query, "limit" to "6", *more).rows("Items") }
                        .orEmpty()
                        .map { row ->
                            val id = row.required("Id")
                            val photo = (row["ImageTags"] as? JsonObject)?.text("Primary")
                            val artwork = photo?.takeIf { kind == SearchGroup.Kind.Person }
                            SearchGroup(
                                row.required("Name"),
                                kind,
                                listOf(id),
                                artwork?.let { Artwork("$id/Primary/$it") },
                            )
                        }
                }
            }
            val holders = arrayOf<Pair<String, String?>>("recursive" to "true", "includeItemTypes" to "BoxSet,Playlist")
            listOf(
                find("Persons", SearchGroup.Kind.Person, emptyArray()),
                find("Items", SearchGroup.Kind.Collection, holders),
                find("Genres", SearchGroup.Kind.Genre, emptyArray()),
            ).awaitAll()
                .flatten()
                .map { group ->
                    async(Dispatchers.IO) {
                        // Jellyfin names people from every library, so ask what this viewer could open.
                        val opens =
                            group.kind == SearchGroup.Kind.Collection ||
                                optionalCopy { tagged(group, "limit" to "0").first > 0 } == true
                        group.takeIf { opens }
                    }
                }.awaitAll()
                .filterNotNull()
                .take(SEARCH_GROUPS)
        }

    private fun tagged(
        group: SearchGroup,
        vararg query: Pair<String, String?>,
    ): Pair<Int, List<JsonObject>> {
        val filter = if (group.kind == SearchGroup.Kind.Person) "personIds" else "genreIds"
        val page =
            get(
                "Items",
                filter to group.ids.joinToString(","),
                "recursive" to "true",
                "includeItemTypes" to "Movie,Series,Video",
                "fields" to "ProviderIds",
                "sortBy" to "PremiereDate",
                "sortOrder" to "Descending",
                *query,
            )
        return page.required("TotalRecordCount").toInt() to page.rows("Items")
    }

    /** Every film and show of a person or genre from [search], newest first. */
    fun titles(group: SearchGroup): List<Title> = groupedTitles(tagged(group).second)

    fun resume(): List<Title> {
        val rows =
            get(
                "UserItems/Resume",
                "mediaTypes" to "Video",
                "fields" to "Overview,ProviderIds",
                "limit" to "30",
            ).rows("Items")
        val episodes = rows.filter { it.text("Type") == "Episode" }
        // Resume omits finished copies. Read each matching sibling season once, without
        // adding cards for episodes Jellyfin didn't put on this viewer's shelf.
        val index =
            if (episodes.isEmpty()) emptyMap() else currentSeries(episodes.mapNotNull { it.text("SeriesId") })
        val seasons =
            episodes.flatMap { row ->
                val show = row.text("SeriesId") ?: return@flatMap emptyList()
                val season = row.text("ParentIndexNumber") ?: return@flatMap emptyList()
                index[show].orEmpty().filter { it != show }.map { it to season }
            }
        val siblings =
            seasons.distinct().flatMap { (show, season) ->
                optionalCopy { episodeRows(show, season) }.orEmpty()
            }
        return cards(rows, index, siblings)
            .map { (_, title) -> title }
            .filterNot {
                (it.kind is TitleKind.Episode || it.kind is TitleKind.Movie) && it.watched && it.offsetMs == 0L
            }
    }

    /**
     * One title for each group of copies in [rows], with the IDs it stands for. [siblings] and the films' other
     * copies add their viewing, but no cards. When [paged], a film keeps one ID whichever page or library lists it.
     */
    internal fun cards(
        rows: List<JsonObject>,
        series: Map<String, List<String>> = emptyMap(),
        siblings: List<JsonObject> = emptyList(),
        paged: Boolean = false,
    ): List<Pair<List<String>, Title>> {
        val listed = rows.mapTo(mutableSetOf()) { it.required("Id") }
        val films = rows.filter { it.text("Type") == "Movie" && it.providers().isNotEmpty() }
        val index = if (films.isEmpty()) emptyMap() else copyIndex("Movie")
        val ids = films.flatMapTo(mutableSetOf()) { index[it.required("Id")].orEmpty() }
        // A rescan may have rematched a film since the index was read.
        val current = optionalCopy { matchedRows("Movie", ids) }.orEmpty()
        val links = current.copyLinks()
        return (rows + siblings + current.filter { it.required("Id") in links })
            .episodeGroups(series, links)
            .filter { group -> group.any { it.required("Id") in listed } }
            .map { group ->
                val film = group.first().required("Id") in links
                val copies = if (paged && film) group.sortedBy { it.required("Id") } else group
                copies.map { it.required("Id") } to copies.mergedTitle(JsonObject::title)
            }
    }

    /** Films and shows this viewer last played, latest first. An episode stands for its show. */
    fun recentlyPlayed(): List<Title> =
        get(
            "Items",
            "recursive" to "true",
            "includeItemTypes" to "Movie,Video,Episode",
            "sortBy" to "DatePlayed",
            "sortOrder" to "Descending",
            "limit" to "60",
        ).rows("Items")
            .map { it.title() }
            .filter { it.lastViewedAtMs != null }
            .map { title ->
                val episode = title.kind as? TitleKind.Episode ?: return@map title
                Title(episode.showTitleId ?: title.id, episode.show, 0, 0, TitleKind.Show(null))
            }.distinctBy { it.id }

    /** Films and shows in this viewer's libraries that Jellyfin calls similar to [id]. */
    fun similar(id: String): List<Title> =
        groupedTitles(get("Items/$id/Similar", "limit" to "20", "fields" to "Overview,ProviderIds").rows("Items"))
            .filter { it.kind is TitleKind.Movie || it.kind is TitleKind.Show }

    /** The trailers and other short videos beside title [id]. */
    fun extras(id: String): List<Extra> =
        listOf("LocalTrailers", "SpecialFeatures")
            .flatMap { list("Items/$id/$it") }
            .distinctBy { it.required("Id") }
            .map { row ->
                val video = row.title()
                val kind = ExtraKind.entries.find { it.name == row.text("ExtraType") } ?: ExtraKind.Other
                Extra(video.id, video.name, kind, video.durationMs, video.poster)
            }.sortedBy { it.kind }

    /**
     * The next episode of each show this viewer has started. Leaves out shows in [resuming], which can still be
     * loading when this starts. With two copies of a show, the one watched further counts.
     */
    suspend fun nextUp(resuming: suspend () -> List<Title>): List<Title> {
        val rows =
            get(
                "Shows/NextUp",
                "enableResumable" to "false",
                "fields" to "Overview,ProviderIds",
                "limit" to "60",
            ).rows("Items")
        if (rows.isEmpty()) return emptyList()
        val index = copyIndex("Series")

        fun show(title: Title) = (title.kind as? TitleKind.Episode)?.showTitleId?.let { index[it]?.first() ?: it }
        val paused = resuming().mapNotNull(::show).toSet()
        return groupedTitles(rows)
            .groupBy { show(it) ?: it.id }
            .filterKeys { it !in paused }
            .values
            .map { copies ->
                copies.maxWith(
                    compareBy(
                        { (it.kind as? TitleKind.Episode)?.season },
                        { (it.kind as? TitleKind.Episode)?.episode },
                    ),
                )
            }
    }

    internal fun groupedTitles(
        rows: List<JsonObject>,
        search: Boolean = false,
        paged: Boolean = search,
    ): List<Title> {
        val shows = rows.filter { it.text("Type") == "Series" }
        val index =
            if ((search && shows.isNotEmpty()) ||
                rows.any { it.text("Type") == "Episode" }
            ) {
                copyIndex("Series")
            } else {
                emptyMap()
            }
        val local = shows.copyLinks()
        val logos = showLogos
        return cards(rows, index, paged = paged)
            .map { (_, title) -> title.withShowLogo(logos) }
            .map { title ->
                // Search appends pages by item ID. Keep the same representative across page boundaries.
                val first = index[title.id]?.first()
                if (search && first != null &&
                    title.kind is TitleKind.Show
                ) {
                    title.copy(id = first, guid = first)
                } else {
                    title
                }
            }.distinctBy { local[it.id]?.first() ?: it.id }
    }

    private class CopyIndex(
        val links: Map<String, List<String>>,
        val logos: Map<String, Artwork>,
    ) {
        private val created = System.nanoTime()
        val isFresh get() = System.nanoTime() - created < 300_000_000_000L
    }

    private val indexes = ConcurrentHashMap<String, CopyIndex>()
    private val showLogos get() = indexes["Series"]?.takeIf(CopyIndex::isFresh)?.logos.orEmpty()

    private val linkFields = setOf("Id", "ProviderIds")

    // Keep the logo tags alongside the links so opening a season never needs one request per episode.
    @Synchronized
    internal fun copyIndex(type: String): Map<String, List<String>> {
        indexes[type]?.takeIf { it.isFresh }?.let { return it.links }
        val rows = mutableListOf<JsonObject>()
        val logos = mutableMapOf<String, Artwork>()
        optionalCopy {
            var read = 0
            do {
                val page =
                    get(
                        "Items",
                        "recursive" to "true",
                        "includeItemTypes" to type,
                        "fields" to "ProviderIds",
                        "enableImages" to (type == "Series").toString(),
                        "enableImageTypes" to "Logo".takeIf { type == "Series" },
                        "enableUserData" to "false",
                        "startIndex" to read.toString(),
                        // Most of the time goes on each request, not on its rows: 10,500 films take 2.0 s this way and 4.9 s by 500.
                        "limit" to "2000",
                    )
                val batch = page.rows("Items")
                if (batch.isEmpty()) break
                read += batch.size
                // Keep only what links copies, not every title's whole response.
                for (row in batch) {
                    if (row.text("Type") != type) continue
                    rows += JsonObject(row.filterKeys(linkFields::contains))
                    if (type == "Series") row.logoArtwork()?.let { logos[row.required("Id")] = it }
                }
            } while (read < page.required("TotalRecordCount").toInt())
        } ?: return emptyMap()
        val links = rows.copyLinks()
        indexes[type] = CopyIndex(links, logos)
        return links
    }

    internal inline fun <T> optionalCopy(read: () -> T): T? =
        try {
            read()
        } catch (_: IOException) {
            null
        }

    // A rescan may have rematched a series since search. Check the small candidate set before
    // using season and episode numbers to associate files from different libraries.
    internal fun currentSeries(shows: List<String>): Map<String, List<String>> {
        val index = copyIndex("Series")
        val ids = shows.flatMapTo(mutableSetOf()) { index[it].orEmpty() }
        if (ids.isEmpty()) return emptyMap()
        return optionalCopy { seriesLinks(ids) }.orEmpty()
    }

    /** Check current links across the whole set, even if a conflicting series is in a later batch. */
    fun seriesLinks(ids: Set<String>): Map<String, List<String>> = matchedRows("Series", ids).copyLinks()

    private fun matchedRows(
        type: String,
        ids: Set<String>,
    ): List<JsonObject> =
        ids
            .chunked(60)
            .flatMap { batch ->
                get("Items", "ids" to batch.joinToString(","), "fields" to "Overview,ProviderIds")
                    .rows("Items")
                    .filter { it.text("Type") == type && it.text("Id") in batch }
            }.groupBy { it.required("Id") }
            .values
            .mapNotNull { it.singleOrNull() }

    private fun episodeRows(
        show: String,
        season: String? = null,
    ) = get("Shows/$show/Episodes", "fields" to "Overview,ProviderIds", "isMissing" to "false", "season" to season)
        .rows("Items")
        // Jellyfin can group folders under one card while retaining each folder's SeriesId.
        .filter { it.text("Type") == "Episode" }

    fun episodes(seriesId: String): List<Title> {
        val index = currentSeries(listOf(seriesId))
        val rows = episodeRows(seriesId)
        val logos = showLogos
        val others = index[seriesId] ?: return rows.map { it.title().withShowLogo(logos) }
        return (rows + others.filter { it != seriesId }.flatMap { optionalCopy { episodeRows(it) }.orEmpty() })
            .episodeGroups(index)
            .map { it.mergedTitle(JsonObject::title).withShowLogo(logos) }
            .sortedWith(
                compareBy({ (it.kind as TitleKind.Episode).season }, { (it.kind as TitleKind.Episode).episode }),
            )
    }

    fun nextEpisode(title: Title): Title? {
        val episode = title.kind as? TitleKind.Episode ?: return null
        val show = episode.showTitleId ?: return null
        val season = episode.season ?: return null
        val number = episode.episodeEnd ?: episode.episode ?: return null
        return episodes(show).firstOrNull { candidate ->
            val other = candidate.kind as? TitleKind.Episode ?: return@firstOrNull false
            (other.season == season && (other.episode ?: -1) > number) ||
                (season > 0 && (other.season ?: -1) > season)
        }
    }

    fun details(id: String): TitleDetails = combinedDetails(get("Items/$id"))

    /** The files after the first of split film [id], in order. Only its first item knows about them. */
    fun laterParts(id: String): List<Title> =
        get("Videos/$id/AdditionalParts").rows("Items").mapIndexed { index, part ->
            part.title().let { it.copy(name = "${it.name} · Part ${index + 2}") }
        }

    /** User data belongs to this item, even when Details shows a sibling's newer viewing. */
    fun progressTitle(id: String): Title = get("Items/$id").title().also { require(it.id == id) }

    internal fun combinedDetails(item: JsonObject): TitleDetails = copies(item).combined()

    private fun List<JsonObject>.combined(): TitleDetails {
        val logos = showLogos
        val copies = map { it.details(logos) }
        if (copies.size == 1) return copies.single()
        return copies.first().copy(
            title = copies.mergedTitle(TitleDetails::title),
            copies = copies.map { it.title },
            versions =
                copies
                    .flatMap { it.versions }
                    .distinctBy { it.parts.single().id }
                    .mapIndexed { i, version -> version.copy(id = i.toLong()) },
        )
    }

    /** [item], then its copies in the viewer's libraries, read again in case a rescan rematched one. */
    private fun copies(item: JsonObject): List<JsonObject> {
        val alone = listOf(item)
        val id = item.required("Id")

        fun read(ids: List<String>) =
            alone +
                ids.filter { it != id }.mapNotNull { other ->
                    optionalCopy { get("Items/$other") }?.takeIf { it.text("Id") == other }
                }
        if (item.text("Type") == "Movie" && item.providers().isNotEmpty()) {
            val rows = read(copyIndex("Movie")[id] ?: return alone).filter { it.text("Type") == "Movie" }
            val links = rows.copyLinks()[id] ?: return alone
            return rows.filter { it.required("Id") in links }
        }
        val title = item.title()
        val kind = title.kind
        // Direct season links and unnumbered episodes don't go through episode matching below.
        val unnumbered = kind is TitleKind.Episode && kind.season == null && kind.showTitleId != null
        if (title.logo == null && (kind is TitleKind.Season || unnumbered)) copyIndex("Series")
        if (kind !is TitleKind.Episode) return alone
        val show = kind.showTitleId ?: return alone
        val season = kind.season ?: return alone
        val index = currentSeries(listOf(show))
        val shows = index[show] ?: return alone
        val candidates =
            shows.filter { it != show }.flatMap { other ->
                optionalCopy { episodeRows(other, season.toString()) }.orEmpty()
            }
        val group = (alone + candidates).episodeGroups(index).first()
        val series = group.associate { it.required("Id") to it.text("SeriesId") }
        return read(series.keys.toList())
            .filter { it.text("SeriesId") == series[it.required("Id")] }
            .episodeGroups(index)
            .first()
    }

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
        if (connection.request(url("System/Info/Public")).required("Id") != serverId ||
            connection.request(url("Users/Me")).required("Id") != user
        ) {
            throw JellyfinError(401, authentication = true)
        }
    }

    internal fun policy(): JsonObject {
        val viewer = connection.request(url("Users/Me"))
        if (viewer.text("Id") != user || viewer.text("ServerId") != serverId) {
            throw JellyfinError(401, authentication = true)
        }
        return viewer["Policy"] as? JsonObject ?: JsonObject(emptyMap())
    }

    internal fun livePolicy(): JsonObject {
        // Jellyfin can list channels even when the viewer cannot play media.
        val policy = policy()
        if (policy.text("EnableLiveTvAccess") != "true" || policy.text("EnableMediaPlayback") != "true") {
            throw SourceRefused("Live TV playback is disabled for this viewer")
        }
        return policy
    }

    /**
     * [id]'s details with the files the viewer may download from it and its copies. The download endpoint takes an
     * item, not a media source. Never substitute the stream URL.
     */
    fun detailsWithDownloads(id: String): Pair<TitleDetails, List<MediaPart>> {
        val rows = copies(get("Items/$id"))
        check(rows.first().text("Id") == id)
        val details = rows.combined()
        val items =
            rows
                .filter {
                    it.text("CanDownload") == "true" && it.text("Type") in setOf("Movie", "Episode") &&
                        (it.text("PartCount")?.toIntOrNull() ?: 1) <= 1
                }.map { it.required("Id") }
        val parts = details.versions.flatMap { it.parts }
        return details to
            items.mapNotNull { item ->
                parts.singleOrNull { it.titleId == item && it.id == item && (it.size ?: 0) > 0 }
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

    /**
     * Reads an [artworkUrl] back so the image loader can ask for the pixels a screen draws, as WebP. Null for
     * a URL this server didn't build. Without a quality, Jellyfin's WebP is larger than its JPEG.
     */
    fun sizedArtwork(url: HttpUrl): SizedArtwork? {
        if (!ownsArtwork(url)) return null
        val width = url.queryParameter("maxWidth")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val height = url.queryParameter("maxHeight")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        // Cover the crop. A maximum would fit a 4:3 still inside a wide card and leave it short. A logo is shown whole.
        val bound = if (url.pathSegments.last() == "Logo") "max" else "fill"
        return SizedArtwork(width, height) { size ->
            url
                .newBuilder()
                .removeAllQueryParameters("maxWidth")
                .removeAllQueryParameters("maxHeight")
                .addQueryParameter("${bound}Width", size.toString())
                .addQueryParameter("${bound}Height", (size * height / width).toString())
                .addQueryParameter("format", "Webp")
                .addQueryParameter("quality", "80")
                .build()
                .toString()
        }
    }

    /** The theme of show [id], for [calls], or null when it has none beside its files. */
    fun themeMusic(id: String): HttpUrl? {
        val song = get("Items/$id/ThemeSongs").rows("Items").firstOrNull()?.text("Id") ?: return null
        return url("Audio/$song/stream", "static" to "true")
    }

    fun artworkUrl(
        artwork: Artwork,
        width: Int,
        height: Int,
    ): HttpUrl {
        // A chapter's picture has its number in the type.
        val id = artwork.path.substringBefore('/')
        val tag = artwork.path.substringAfterLast('/')
        val type = artwork.path.substring(id.length + 1, artwork.path.length - tag.length - 1)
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
