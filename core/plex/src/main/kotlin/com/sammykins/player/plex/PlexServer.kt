package com.sammykins.player.plex

import com.sammykins.player.model.Artwork
import com.sammykins.player.model.Credit
import com.sammykins.player.model.Extra
import com.sammykins.player.model.GroupEditor
import com.sammykins.player.model.Hub
import com.sammykins.player.model.LibraryChoice
import com.sammykins.player.model.LibraryFilter
import com.sammykins.player.model.LibraryQuery
import com.sammykins.player.model.LibrarySection
import com.sammykins.player.model.LibrarySort
import com.sammykins.player.model.MediaPart
import com.sammykins.player.model.QUEUE_LIMIT
import com.sammykins.player.model.SEARCH_GROUPS
import com.sammykins.player.model.STARS
import com.sammykins.player.model.SavedFile
import com.sammykins.player.model.SearchGroup
import com.sammykins.player.model.SearchResults
import com.sammykins.player.model.SectionKind
import com.sammykins.player.model.Sidecar
import com.sammykins.player.model.StreamLimit
import com.sammykins.player.model.StreamProfile
import com.sammykins.player.model.SubtitleSource
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.model.TitleGroup
import com.sammykins.player.model.TitleKind
import com.sammykins.player.model.copyGroups
import com.sammykins.player.model.cuts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.SocketFactory

/** Download only on explicit selection. Plex saves its downloads for the current account. */
class SubtitleMatch(
    val track: Sidecar,
    val provider: String?,
    val download: suspend () -> SubtitleSource,
)

/** Where a saved part's file is on Plex now, from [PlexServer.locate]. */
sealed interface Located {
    /** [part] is the same file at its current address, or the closest version when that file has gone. */
    data class Found(
        val details: TitleDetails,
        val part: MediaPart,
    ) : Located

    /** Plex still has the title but no file this app can play. */
    data object NoFile : Located

    /** Plex no longer has the title. */
    data object Gone : Located
}

/** An extra's video for a media data source. Neither [url] nor [calls] exposes the server's credential. */
class ExtraStream internal constructor(
    val title: Title,
    val url: HttpUrl,
    val calls: Call.Factory,
)

@Serializable
internal class Connection(
    val uri: String,
    val local: Boolean,
    val relay: Boolean = false,
) {
    val priority: Int get() =
        when {
            relay -> 2
            local -> 0
            else -> 1
        }
}

@Serializable
private class Resource(
    val name: String,
    val clientIdentifier: String,
    val provides: String,
    val accessToken: String? = null,
    val connections: List<Connection> = emptyList(),
    val owned: Boolean = false,
)

@Serializable
data class HomeUser(
    val uuid: String,
    val title: String,
    val admin: Boolean,
    @SerialName("protected") val requiresPin: Boolean,
    val updatedAt: Long = 0,
) {
    init {
        require(uuid.matches(PlexScope.memberId) && title.isNotBlank())
    }
}

@Serializable
private class Household(
    val users: List<HomeUser>,
)

class PlexAccount internal constructor(
    private val device: PlexDevice,
    token: String,
    private val switched: Boolean = false,
) {
    @Volatile private var credential = token

    internal val watchlist = PlexWatchlist(device, this)

    @Volatile private var limited: Boolean? = null

    /** Whether Plex Home limits this viewer, as it does a child. No answer counts as yes. */
    internal fun isRestricted(): Boolean {
        limited?.let { return it }
        val user =
            try {
                withCredential { device.call("user", token = it) }.jsonObject
            } catch (_: IOException) {
                return true
            }
        return (user["restricted"]?.jsonPrimitive?.booleanOrNull ?: true).also { limited = it }
    }

    internal val together = WatchTogether(device, this)

    fun userId(): String =
        withCredential {
            device.call("user", token = it)
        }.jsonObject.getValue("uuid").jsonPrimitive.content

    /** Only a switched member needs a saved credential. The device key already restores its owner. */
    fun sealMember(
        key: SecretKey,
        user: HomeUser,
    ): String {
        check(switched)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(user.uuid.toByteArray())
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(credential.toByteArray()))
    }

    fun restoreMember(
        key: SecretKey,
        user: HomeUser,
        sealed: String,
    ): PlexAccount = PlexAccount(device, unseal(key, user, sealed), switched = true)

    companion object {
        fun canRestoreMember(
            key: SecretKey,
            user: HomeUser,
            sealed: String,
        ): Boolean = unseal(key, user, sealed).isNotBlank()

        private fun unseal(
            key: SecretKey,
            user: HomeUser,
            sealed: String,
        ): String {
            val bytes = Base64.getDecoder().decode(sealed)
            require(bytes.size > 12 + 16)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
            cipher.updateAAD(user.uuid.toByteArray())
            return cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
        }
    }

    fun homeUsers(): List<HomeUser> =
        json
            .decodeFromJsonElement<Household>(withCredential { device.call("home/users", token = it) })
            .users
            .also { require(it.isNotEmpty() && it.distinctBy(HomeUser::uuid).size == it.size) }

    /** Never exchange a member's rejected credential for the device owner's. */
    fun switchUser(
        user: HomeUser,
        pin: String?,
    ): PlexAccount? {
        require(pin == null || pin.matches(Regex("[0-9]{4}")))
        val reply =
            try {
                withCredential { token ->
                    device.call(
                        "home/users/${user.uuid}/switch",
                        buildJsonObject {},
                        token,
                        pin?.let { "pin" to it },
                    )
                }.jsonObject
            } catch (error: PlexHttpException) {
                if (pin != null && (error.status == 403 || error.status == 422)) return null
                throw error
            }
        require(reply.getValue("uuid").jsonPrimitive.content == user.uuid)
        val token = reply.getValue("authToken").jsonPrimitive.content
        require(token.isNotBlank() && token != "null")
        return PlexAccount(device, token, switched = true)
    }

    fun servers(): List<ServerChoice> = withCredential(::resources)

    internal fun <T> withCredential(request: (String) -> T): T {
        val attempted = credential
        return try {
            request(attempted)
        } catch (error: PlexHttpException) {
            if (!error.status.rejectsCredential) throw error
            refreshed(attempted, request)
        }
    }

    @Synchronized
    private fun renew(rejected: String): String {
        if (switched) throw PlexSignInRequired()
        if (credential == rejected) credential = device.refreshToken()
        return credential
    }

    private fun <T> refreshed(
        attempted: String,
        request: (String) -> T,
    ): T =
        try {
            request(renew(attempted))
        } catch (error: PlexHttpException) {
            if (error.status.rejectsCredential) throw PlexSignInRequired()
            throw error
        }

    private fun renewServerAccess(identifier: String): ServerAccess =
        refreshed(credential, ::resources).firstOrNull { it.identifier == identifier }?.access
            ?: throw PlexHttpException(403)

    private fun resources(token: String): List<ServerChoice> =
        json
            .decodeFromJsonElement<List<Resource>>(
                device.call("resources?includeHttps=1&includeRelay=1&includeIPv6=1", token = token),
            ).filter {
                "server" in it.provides.split(',') && PlexScope.validMachine(it.clientIdentifier)
            }.groupBy(Resource::clientIdentifier)
            .map { (machine, resources) ->
                val first = resources.first()
                ServerChoice(
                    first.name.lines().joinToString(" "),
                    machine,
                    resources
                        .filter {
                            it.accessToken == first.accessToken
                        }.flatMap { it.connections }
                        .distinctBy { it.uri },
                    device,
                    ServerAccess(first.accessToken ?: token, first.owned),
                    this,
                    refreshAccess = { renewServerAccess(machine) },
                )
            }
}

/** All secure addresses timed out or were unreachable, without a conflicting identity or access denial. */
class ServerUnreachable internal constructor() : IOException("No secure connection reached the selected Plex server")

internal class ServerAccess(
    val token: String,
    /** Whether this viewer runs the server, rather than sharing it. */
    val owned: Boolean = false,
)

class ServerChoice internal constructor(
    val name: String,
    val identifier: String,
    private val connections: List<Connection>,
    private val device: PlexDevice,
    internal val access: ServerAccess,
    private val account: PlexAccount,
    private val refreshAccess: () -> ServerAccess,
) {
    fun connect(storageId: String = identifier): PlexServer = reconnect(storageId, null)

    internal fun reconnect(
        storageId: String,
        previous: PlexServer?,
    ): PlexServer {
        require(PlexScope.read(storageId)?.machine == identifier)
        val url = reachableAddress()
        if (previous?.storageId == storageId && previous.base == url) return previous
        return PlexServer(url, device, access, identifier, storageId, account, refreshAccess)
    }

    private class ProbeResult(
        val address: HttpUrl?,
        val rejected: Boolean,
    )

    // Give local, then direct remote, a head start. Keep slow candidates in the race
    // without waiting a full socket timeout for each unreachable interface.
    private fun reachableAddress(): HttpUrl {
        val groups =
            connections
                .groupBy(Connection::priority)
                .toSortedMap()
                .values
                .iterator()
        val pending = mutableListOf<Call>()
        val results = LinkedBlockingQueue<ProbeResult>()
        var remaining = 0
        var rejected = false
        try {
            for (group in groups) {
                for (connection in group) {
                    val url = connection.uri.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: continue
                    pending.add(probe(url, results))
                    remaining++
                }
                val waitMillis = if (groups.hasNext()) 350L else 10_000L
                val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis)
                while (remaining > 0) {
                    val result = results.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS) ?: break
                    remaining--
                    result.address?.let { return it }
                    rejected = rejected || result.rejected
                }
            }
        } finally {
            pending.forEach(Call::cancel)
        }
        if (pending.isNotEmpty() && !rejected) throw ServerUnreachable()
        throw IOException("No secure connection reached the selected Plex server")
    }

    private fun probe(
        url: HttpUrl,
        results: LinkedBlockingQueue<ProbeResult>,
    ): Call {
        val request =
            Request
                .Builder()
                .url(requireNotNull(url.resolve("/identity")))
                .deviceHeaders(device.identifier)
                .build()
        val call = device.http.newCall(request)
        call.enqueue(
            object : Callback {
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) {
                    results.add(ProbeResult(null, e is javax.net.ssl.SSLException))
                }

                override fun onResponse(
                    call: Call,
                    response: Response,
                ) {
                    val address = url.takeIf { matches(response) }
                    results.add(ProbeResult(address, response.code != 404 && response.code < 500))
                }
            },
        )
        return call
    }

    private fun matches(response: Response): Boolean =
        try {
            response.use {
                it.isSuccessful && json
                    .parseToJsonElement(it.body.string())
                    .jsonObject["MediaContainer"]
                    ?.jsonObject
                    ?.get("machineIdentifier")
                    ?.jsonPrimitive
                    ?.content == identifier
            }
        } catch (_: IOException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
}

enum class PlayState { PLAYING, PAUSED, STOPPED }

/** Library section ids for the server's collections and video playlists, which are not Plex libraries. */
private const val COLLECTIONS = "collections"
private const val PLAYLISTS = "playlists"
private const val LIBRARY_EXCLUDES =
    "Genre,Collection,Director,Writer,Role,Image,UltraBlurColors,Country,Rating,Label,Producer"

private fun HttpUrl.Builder.titleFields(includeMedia: Boolean = false) =
    addQueryParameter("includeGuids", "1")
        .addQueryParameter("excludeElements", if (includeMedia) LIBRARY_EXCLUDES else "Media,$LIBRARY_EXCLUDES")

class PlexServer internal constructor(
    internal val base: HttpUrl,
    private val device: PlexDevice,
    access: ServerAccess,
    val identifier: String,
    /** Local keys include the Home member. Plex requests always use the real machine identifier. */
    val storageId: String,
    private val account: PlexAccount,
    private val refreshAccess: () -> ServerAccess,
    socketFactory: SocketFactory? = null,
    dns: Dns? = null,
) {
    val watchlist get() = account.watchlist
    val together get() = account.together

    @Volatile private var access = access

    internal val owned get() = access.owned

    val groupEditor: GroupEditor = PlexGroups(this)

    @Synchronized
    private fun renew(rejected: ServerAccess): ServerAccess {
        if (access === rejected) access = refreshAccess()
        return access
    }

    private val http =
        device.http
            .newBuilder()
            .apply {
                if (socketFactory != null) socketFactory(socketFactory)
                if (dns != null) dns(dns)
            }.addInterceptor { chain ->
                val request = chain.request()
                require(request.url.isHttps && request.url.host == base.host && request.url.port == base.port)

                fun withAccess(current: ServerAccess) =
                    request
                        .newBuilder()
                        .deviceHeaders(device.identifier)
                        .header("X-Plex-Token", current.token)
                        .build()

                val attempted = access
                val response = chain.proceed(withAccess(attempted))
                if (!response.code.rejectsCredential) {
                    response
                } else {
                    response.close()
                    val renewed =
                        try {
                            renew(attempted)
                        } catch (error: IOException) {
                            // A failed credential refresh must not look like a missing or offline title.
                            if (error is PlexSignInRequired) throw error
                            throw PlexHttpException(response.code).apply { initCause(error) }
                        }
                    chain.proceed(withAccess(renewed))
                }
            }.build()

    val downloadQueue by lazy { DownloadQueue(base, http) }

    /** For hosts other than this server, such as an online trailer's. Adds no credential. */
    private val open =
        device.http
            .newBuilder()
            .followRedirects(true)
            .build()

    /** Route download calls separately from the server connection shared by playback and browsing. */
    fun onNetwork(
        socketFactory: SocketFactory,
        dns: Dns,
    ): PlexServer = PlexServer(base, device, access, identifier, storageId, account, refreshAccess, socketFactory, dns)

    private val timelineChanges =
        MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** Invalidates consumers of server-side viewing progress after Plex accepts a bookmark. */
    val viewingProgressChanges = timelineChanges.asSharedFlow()

    /** For a media data source. The part URL never contains a credential. */
    val calls: Call.Factory get() = http

    // A cold seek into a converted film can take longer than a normal metadata request.
    val convertedCalls: Call.Factory by lazy { http.newBuilder().readTimeout(45, TimeUnit.SECONDS).build() }

    val liveTv by lazy { PlexLiveTv(base, storageId, convertedCalls) }

    /** Preview JPEG from the original's BIF index, when the server generated one. */
    fun frameUrl(
        partId: String,
        offsetMs: Long,
    ): HttpUrl =
        base
            .newBuilder()
            .addPathSegments("library/parts")
            .addPathSegment(partId)
            .addPathSegments("indexes/sd")
            .addPathSegment(offsetMs.coerceAtLeast(0).toString())
            .fragment(artworkScope)
            .build()

    private fun sources(section: LibrarySection) =
        if (section.id == "merged:${section.kind}") sections().filter { it.kind == section.kind } else listOf(section)

    fun libraryChoices(
        section: LibrarySection,
        filter: LibraryFilter,
    ): List<LibraryChoice> {
        val type =
            when {
                section.kind == SectionKind.Movies -> "1"
                filter == LibraryFilter.Resolution -> "4"
                else -> "2"
            }
        val choices =
            sources(section)
                .flatMap { source ->
                    val url =
                        base
                            .newBuilder()
                            .addPathSegments("library/sections")
                            .addPathSegment(source.id)
                            .addPathSegment(filter.name.lowercase())
                            .addQueryParameter("type", type)
                            .build()
                    container(url).rows("Directory").mapNotNull { row ->
                        val key = row.text("key") ?: return@mapNotNull null
                        LibraryChoice(key, row.text("title") ?: key)
                    }
                }.distinctBy { it.key }
        return when (filter) {
            LibraryFilter.Year -> choices.sortedByDescending { it.label }
            LibraryFilter.Resolution -> choices
            else -> choices.sortedBy { it.label.lowercase() }
        }
    }

    // Plex returns HTTP 500 for episode format filters on /library/all. Resolve just the matching
    // shows in each section, then let Plex sort and page that union like any other merged query.
    private fun matchingShows(
        section: LibrarySection,
        query: LibraryQuery,
    ): String =
        sources(section)
            .flatMap { source ->
                val url =
                    base
                        .newBuilder()
                        .addPathSegments("library/sections")
                        .addPathSegment(source.id)
                        .addPathSegment("all")
                        .addQueryParameter("type", "2")
                        .addQueryParameter("excludeElements", "Genre,Role,Image,Rating,Collection,UltraBlurColors")
                        .apply { query.applyFormat(this, true) }
                        .build()
                container(url).rows("Metadata").mapNotNull { it.text("ratingKey") }
            }.joinToString(",")

    fun libraryPage(
        section: LibrarySection,
        previous: LibraryPage? = null,
        query: LibraryQuery = LibraryQuery(),
        /** One large page of titles picked at random. Plex reorders every request, so there is no next page. */
        shuffle: Boolean = false,
    ): LibraryPage {
        val offset = if (previous == null) 0 else requireNotNull(previous.nextOffset)
        // Collections and playlists come in one response, so they are one page.
        when (section.kind) {
            SectionKind.Collections -> return LibraryPage(collections(), null)
            SectionKind.Playlists -> return LibraryPage(playlists(), null)
            else -> Unit
        }
        val pageSize = if (shuffle) QUEUE_LIMIT else 60
        val shows = section.kind == SectionKind.Shows
        val merged = section.id == "merged:${section.kind}"
        val matches =
            if (merged && shows && (query.hdr || LibraryFilter.Resolution in query.filters)) {
                previous?.matchingShows ?: matchingShows(section, query)
            } else {
                null
            }
        if (matches == "") return LibraryPage(emptyList(), null)
        val url =
            base
                .newBuilder()
                .apply {
                    if (merged) {
                        addPathSegments("library/all")
                        addQueryParameter("type", if (shows) "2" else "1")
                    } else {
                        require(section.id.toIntOrNull()?.let { it > 0 } == true)
                        addPathSegments("library/sections").addPathSegment(section.id).addPathSegment("all")
                    }
                    if (shuffle) {
                        addQueryParameter("sort", "random")
                    } else if (merged || query.sort != LibrarySort.Title || query.descending) {
                        addQueryParameter("sort", query.sort.field + if (query.descending) ":desc" else "")
                    }
                    if (query.unwatched) addQueryParameter(if (shows) "unwatchedLeaves" else "unwatched", "1")
                    if (matches != null) addQueryParameter("id", matches) else query.applyFormat(this, shows)
                    for ((filter, choice) in query.filters) {
                        if (filter != LibraryFilter.Resolution) addQueryParameter(filter.name.lowercase(), choice.key)
                    }
                }.titleFields()
                .addQueryParameter("X-Plex-Container-Start", offset.toString())
                .addQueryParameter("X-Plex-Container-Size", pageSize.toString())
                .build()
        val page = container(url)
        val rows = page.rows("Metadata")
        val end = offset + rows.size
        val total = page.text("totalSize")?.toIntOrNull()
        val more = rows.isNotEmpty() && !shuffle && (total?.let { end < it } ?: (rows.size == pageSize))
        val next = end.takeIf { more }
        // Keep identities across page boundaries. A later copy can even bridge two earlier groups.
        val records =
            previous?.records.orEmpty() +
                rows.mapNotNull {
                    when (it.text("type")) {
                        "movie", "show" -> LibraryRecord(it)
                        else -> null
                    }
                }
        val cached = records.firstOrNull()?.let { copyIndexes[it.type] }
        val index = cached?.takeIf { it.matches(records) }?.groups.orEmpty()
        return LibraryPage(records.mergedTitles(index), next, end, records, matches, index)
    }

    /** Reconcile a visible page against the complete identity graph without holding up its first paint. */
    fun mergeLibraryCopies(page: LibraryPage): LibraryPage {
        val kind = page.records.firstOrNull()?.type ?: return page
        val index = copyIndex(kind, page.records)
        if (index === page.copyIndex) return page
        return LibraryPage(
            page.records.mergedTitles(index),
            page.nextOffset,
            page.loadedCount,
            page.records,
            page.matchingShows,
            index,
        )
    }

    /** Plex indexes guest appearances and episode directors separately from series credits. */
    suspend fun filmography(
        job: Credit.Job,
        id: Long?,
        name: String,
    ): List<Title> =
        coroutineScope {
            listOf("1", "2", "4")
                .map { type ->
                    async(Dispatchers.IO) {
                        libraryRecords(type, ::LibraryRecord) {
                            addQueryParameter(job.name.lowercase(), id?.toString() ?: name)
                        }.mergedTitles(emptyMap())
                    }
                }.awaitAll()
                .flatten()
        }

    /** Every movie, show and episode of a person or genre from [search]. */
    suspend fun titles(group: SearchGroup): List<Title> =
        coroutineScope {
            val types = if (group.kind == SearchGroup.Kind.Genre) listOf("1", "2") else listOf("1", "2", "4")
            types
                .flatMap { type ->
                    group.ids.map { filter ->
                        async(Dispatchers.IO) {
                            libraryRecords(type, ::LibraryRecord) {
                                addQueryParameter(filter.substringBefore('='), filter.substringAfter('='))
                            }.mergedTitles(emptyMap())
                        }
                    }
                }.awaitAll()
                .flatten()
                .distinctBy { it.id }
        }

    private fun searchGroups(
        hubs: List<JsonObject>,
        wanted: List<String>,
    ): List<SearchGroup> {
        // Plex lists a person or genre once for each library that has one, by an ID they share.
        val tags = { jobs: List<String> ->
            hubs
                .filter { it.text("type") in jobs }
                .flatMap { it.rows("Directory") }
                .filter { matchesQuery(wanted, it.text("tag")) && it.text("filter")?.matches(tagFilter) == true }
                .groupBy { requireNotNull(it.text("tag")) }
        }
        val people =
            tags(Credit.Job.entries.map { it.name.lowercase() }).map { (name, rows) ->
                val photo = rows.firstNotNullOfOrNull { row -> row.text("thumb")?.takeIf { it.startsWith("https://") } }
                val ids = rows.mapNotNull { it.text("filter") }.distinct()
                SearchGroup(name, SearchGroup.Kind.Person, ids, photo?.let(::Artwork))
            }
        val genres =
            tags(listOf("genre")).map { (name, rows) ->
                SearchGroup(name, SearchGroup.Kind.Genre, rows.mapNotNull { it.text("filter") }.distinct())
            }
        // The search names a collection without the ID its page needs.
        val collections =
            if (hubs.none { it.text("type") == "collection" && it.rows("Directory").isNotEmpty() }) {
                emptyList()
            } else {
                try {
                    collections().filter { matchesQuery(wanted, it.name) }
                } catch (_: IOException) {
                    emptyList()
                }
            }
        val playlists =
            hubs
                .flatMap { it.rows("Metadata") }
                .filter { it.text("type") == "playlist" && it.text("playlistType") == "video" }
                .map { it.title() }
                .filter { matchesQuery(wanted, it.name) }
        val holders = (collections + playlists).map { SearchGroup(it.name, SearchGroup.Kind.Collection, listOf(it.id)) }
        return (people + holders + genres).take(SEARCH_GROUPS)
    }

    suspend fun search(query: String): SearchResults {
        val wanted = searchWords(query)
        if (wanted.isEmpty()) return SearchResults(emptyList())
        val url =
            requireNotNull(base.resolve("/hubs/search"))
                .newBuilder()
                .addQueryParameter("query", query.trim())
                .addQueryParameter("limit", "24")
                .titleFields()
                .build()
        val results =
            withContext(Dispatchers.IO) {
                suspendCancellableCoroutine { continuation ->
                    val call = http.newCall(Request.Builder().url(url).build())
                    continuation.invokeOnCancellation { call.cancel() }
                    continuation.resumeWith(runCatching { call.container() })
                }
            }
        val hubs = results.rows("Hub")
        val titles =
            hubs
                .flatMap { it.rows("Metadata") }
                .filter { it.text("type") in searchableKinds }
                // Some hubs contain discovery results with no rating key on this server.
                .filter { !it.text("ratingKey").isNullOrBlank() && !it.text("title").isNullOrBlank() }
                // Plex also returns spelling guesses and titles related by cast or genre; keep only real matches.
                .filter { matchesQuery(wanted, it.text("title"), it.text("originalTitle")) }
                .copyGroups()
                .map { it.mergedTitle() }
        return SearchResults(titles, groups = withContext(Dispatchers.IO) { searchGroups(hubs, wanted) })
    }

    /** Resolve the public identifier locally on PMS, without asking Plex's subtitle provider. */
    suspend fun stremioSubtitles(
        title: Title,
        language: String,
    ): List<SubtitleMatch> =
        withContext(Dispatchers.IO) {
            val item = metadata(title.id).singleOrNull() ?: return@withContext emptyList()
            if (item.text("ratingKey") != title.id || (title.guid != null && item.text("guid") != title.guid)) {
                return@withContext emptyList()
            }
            // A saved movie has no kind in its offline snapshot. Use the matched server metadata.
            val kind = item.title().kind
            val owner =
                if (kind is TitleKind.Episode) {
                    val show = item.text("grandparentRatingKey")?.toLongOrNull() ?: return@withContext emptyList()
                    metadata(show.toString()).singleOrNull { it.text("ratingKey") == show.toString() }
                } else {
                    item
                }
            val imdb =
                owner?.rows("Guid")?.firstNotNullOfOrNull { row ->
                    row.text("id")?.takeIf { it.startsWith("imdb://tt") }?.removePrefix("imdb://")
                } ?: return@withContext emptyList()
            StremioSubtitles.search(imdb, kind, language)
        }

    suspend fun findSubtitles(
        titleId: String,
        language: String,
    ): List<SubtitleMatch> =
        withContext(Dispatchers.IO) {
            require(titleId.toLongOrNull()?.let { it > 0 } == true)
            require(language.matches(Regex("[a-z]{2}")))
            val endpoint = base.newBuilder().addPathSegments("library/metadata/$titleId/subtitles").build()
            val search =
                endpoint
                    .newBuilder()
                    .addQueryParameter("language", language)
                    .addQueryParameter("hearingImpaired", "0")
                    .addQueryParameter("forced", "0")
                    .build()
            val results = container(search)
            if (results["Stream"] == null && results.text("size") != "0") throw IOException("Invalid subtitle results")
            results
                .rows("Stream")
                .mapNotNull { row ->
                    val track = row.sidecar() ?: return@mapNotNull null
                    // An online result replaces text cues in place, outside the native sidecar renderer.
                    if (track.format != Sidecar.Format.Srt &&
                        track.format != Sidecar.Format.WebVtt
                    ) {
                        return@mapNotNull null
                    }
                    SubtitleMatch(track, row.text("providerTitle")) {
                        withContext(Dispatchers.IO) {
                            val url = endpoint.newBuilder().addQueryParameter("key", row.text("key")).build()
                            send("PUT", url)
                            awaitSubtitle(track)
                        }
                    }
                }.distinctBy { it.track.id }
        }

    // Plex acknowledges the download before the stream is readable. Never substitute another result.
    private suspend fun awaitSubtitle(track: Sidecar): SubtitleSource {
        val source = subtitle(track)
        repeat(6) { attempt ->
            if (attempt > 0) delay(250L shl (attempt - 1))
            val bytes = source.read()
            if (bytes != null) return SubtitleSource(track) { bytes }
        }
        throw IOException("Subtitle unavailable")
    }

    fun subtitles(part: MediaPart): List<SubtitleSource> = part.sidecars.map(::subtitle)

    private fun subtitle(track: Sidecar): SubtitleSource {
        val url =
            base
                .newBuilder()
                .encodedPath("/library/streams/${track.id}.${track.format.extension}")
                .addQueryParameter("encoding", "utf-8")
                .build()
        return SubtitleSource(track) {
            val call = http.newCall(Request.Builder().url(url).build())
            call.timeout().timeout(10, TimeUnit.SECONDS)
            call.execute().use { response ->
                if (response.code != 200) return@use null
                val source = response.body.source()
                if (source.request(SubtitleSource.MAX_BYTES + 1L)) return@use null
                source.readByteArray()
            }
        }
    }

    fun canConvert(
        part: MediaPart,
        limit: StreamLimit,
        audio: Long,
    ): Boolean = conversion(part, limit, audio).accepts(http)

    fun convert(
        part: MediaPart,
        profile: StreamProfile,
        audio: Long,
    ): CastConversion = CastConversion(http, conversion(part, profile, audio))

    private val casting = Any()

    /** Only after Cast is confirmed. PMS ignores IDs in the decision URL in favour of the user's part selection. */
    fun castConversion(
        part: MediaPart,
        profile: StreamProfile,
        audio: Long,
        subtitle: Long?,
    ): CastConversion =
        synchronized(casting) {
            val source = conversionSource(part)
            val request = conversion(part, profile, audio, subtitle, source.index)
            val before = source.value.selectedTracks()
            val wanted = PartTracks(audio, subtitle)
            if (before == wanted) return@synchronized CastConversion(http, request)

            var stream: CastConversion? = null
            try {
                selectTracks(part, before, wanted)
                CastConversion(http, request).also { stream = it }
            } finally {
                // The playlist now owns its tracks. Don't undo a later selection made by another client.
                try {
                    val current = conversionSource(part).value.selectedTracks()
                    val restore =
                        PartTracks(
                            if (current.audio == wanted.audio) before.audio else current.audio,
                            if (current.subtitle == wanted.subtitle) before.subtitle else current.subtitle,
                        )
                    if (restore != current) selectTracks(part, current, restore)
                } catch (e: Exception) {
                    stream?.close()
                    throw e
                }
            }
        }

    private data class PartTracks(
        val audio: Long,
        val subtitle: Long?,
    )

    private fun JsonObject.selectedTracks(): PartTracks {
        val streams = rows("Stream").filter { it.text("selected") in setOf("true", "1") }
        val audio = streams.singleOrNull { it.text("streamType") == "2" } ?: throw ConversionRefused()
        val subtitles = streams.filter { it.text("streamType") == "3" }
        if (subtitles.size > 1) throw ConversionRefused()

        fun JsonObject.id() = text("id")?.toLongOrNull() ?: throw ConversionRefused()
        return PartTracks(audio.id(), subtitles.singleOrNull()?.id())
    }

    private fun selectTracks(
        part: MediaPart,
        from: PartTracks,
        to: PartTracks,
    ) {
        val url =
            base
                .newBuilder()
                .addPathSegments("library/parts")
                .addPathSegment(part.id)
                .addQueryParameter("allParts", if (part.rest.isEmpty()) "0" else "1")
        if (from.audio != to.audio) url.addQueryParameter("audioStreamID", to.audio.toString())
        if (from.subtitle != to.subtitle) url.addQueryParameter("subtitleStreamID", (to.subtitle ?: 0L).toString())
        val request =
            Request
                .Builder()
                .url(url.build())
                .put(ByteArray(0).toRequestBody())
                .build()
        http.newCall(request).execute().use { if (!it.isSuccessful) throw ConversionRefused() }
    }

    /** Resolve the server's media index again: the details screen merges and sorts copies. */
    private fun conversionSource(part: MediaPart): IndexedValue<JsonObject> {
        val id = part.titleId ?: throw ConversionRefused()
        val versions = metadata(id).singleOrNull()?.rows("Media").orEmpty()
        return versions
            .mapIndexedNotNull { index, version ->
                val files = version.rows("Part")
                val same = files.map { it.text("id") } == listOf(part.id) + part.rest.map { it.id }
                if (same) IndexedValue(index, files.first()) else null
            }.singleOrNull() ?: throw ConversionRefused()
    }

    private fun conversion(
        part: MediaPart,
        profile: StreamProfile,
        audio: Long,
        subtitle: Long? = null,
        index: Int = conversionSource(part).index,
    ): HlsRequest {
        val title = requireNotNull(part.titleId)
        return HlsRequest(base, device.identifier, title, index, profile, audio, subtitle, part.rest.isNotEmpty())
    }

    fun partUrl(
        part: MediaPart,
        download: Boolean = false,
    ): HttpUrl {
        require(part.key.startsWith("/library/parts/"))
        val url = requireNotNull(base.resolve(part.key))
        require(url.encodedPath.startsWith("/library/parts/") && url.query == null)
        return if (download) url.newBuilder().addQueryParameter("download", "1").build() else url
    }

    internal fun container(
        url: HttpUrl,
        method: String = "GET",
    ): JsonObject {
        val body = ByteArray(0).toRequestBody().takeIf { method != "GET" }
        return http
            .newCall(
                Request
                    .Builder()
                    .url(url)
                    .method(method, body)
                    .build(),
            ).container()
    }

    private fun Call.container(): JsonObject {
        val response = read() as? JsonObject
        return response?.get("MediaContainer") as? JsonObject ?: throw IOException("Missing Plex media container")
    }

    private fun continueWatchingCards(): List<JsonObject> {
        val page =
            container(
                base
                    .newBuilder()
                    .addPathSegments("hubs/continueWatching")
                    .titleFields(includeMedia = true)
                    .build(),
            )
        val rows = page.rows("Metadata") + page.rows("Hub").flatMap { it.rows("Metadata") }
        val copies =
            try {
                rows.numberedCopies { copyIndex("show") }
            } catch (error: IOException) {
                if (error is PlexSignInRequired) throw error
                // An unavailable library index must not hide an otherwise usable shelf.
                emptyMap()
            }
        return rows.map { HomeSnapshot.resumeCard(it, copies[it.text("ratingKey")]) }
    }

    /**
     * This server's titles from the Watchlist, in its order. [missing] keeps the ones it doesn't have in their places,
     * except for a restricted viewer, whose server may be hiding them on purpose.
     */
    fun watchlistTitles(missing: Boolean = false): List<Title> {
        val listed = watchlist.titles()
        val owned = owned(listed.keys)
        val all = missing && owned.size < listed.size && !account.isRestricted()
        return listed.mapNotNull { (guid, title) -> owned[guid] ?: title.takeIf { all } }.distinctBy { it.id }
    }

    /** This server's playable copies of titles Plex knows by [guids]. */
    internal fun owned(guids: Collection<String>): Map<String?, Title> =
        matchWatchlist(guids) { type, some ->
            libraryRecords(
                type,
                { it },
                includeMedia = type == "1",
            ) { addQueryParameter("guid", some.joinToString(",")) }
        }

    /** Wikipedia ignores the limits on a child's library, so a restricted viewer never gets to ask it. */
    internal fun mayDescribe(): Boolean = !account.isRestricted()

    /** Up to [limit] films and series that fit [description], likeliest first, as Plex describes them. */
    internal suspend fun described(
        description: String,
        limit: Int,
    ): List<Title> =
        withContext(Dispatchers.IO) {
            check(mayDescribe())
            wikipediaTitles(description)
                .take(limit + 3)
                .map { async { watchlist.matching(it) } }
                .awaitAll()
                .filterNotNull()
                .distinctBy { it.guid }
                .take(limit)
        }

    fun continueWatching(): List<Title> = HomeSnapshot.continuingTitles(continueWatchingCards())

    /** Fetch a complete snapshot, reporting Continue Watching before fetching the promoted hubs. */
    suspend fun homeSnapshot(
        previous: HomeSnapshot? = null,
        onContinueWatching: (Hub) -> Unit = {},
    ): HomeSnapshot {
        val (continuing, hub) =
            withContext(Dispatchers.IO) {
                val cards = continueWatchingCards()
                cards to Hub("continueWatching", "Continue Watching", HomeSnapshot.continuingTitles(cards))
            }
        onContinueWatching(hub)
        return withContext(Dispatchers.IO) {
            try {
                homeSnapshot(continuing)
            } catch (error: IOException) {
                if (previous?.storageId != storageId || !previous.usable || error is PlexSignInRequired ||
                    (error is PlexHttpException && error.status !in 500..599)
                ) {
                    throw error
                }
                previous.withContinuing(continuing)
            }
        }
    }

    private fun homeSnapshot(continuing: List<JsonObject>): HomeSnapshot =
        HomeSnapshot.from(
            storageId,
            base,
            continuing,
            container(
                requireNotNull(base.resolve("/hubs/promoted"))
                    .newBuilder()
                    .addQueryParameter("count", "20")
                    .addQueryParameter("includeGuids", "1")
                    .build(),
            ).rows("Hub"),
        )

    /** Plex's link to one of the shelves it promotes, or null when this server doesn't promote it. */
    internal fun hubKey(id: String): String? =
        container(
            requireNotNull(base.resolve("/hubs/promoted")).newBuilder().addQueryParameter("count", "1").build(),
        ).rows("Hub").find { it.hubId == id }?.text("key")

    /** A page of a promoted shelf, in the order Home shows it. */
    internal fun hubPage(
        id: String,
        key: String,
        start: Int,
    ): LibraryPage {
        fun read(url: HttpUrl.Builder) =
            container(
                url
                    .addQueryParameter("includeGuids", "1")
                    .addQueryParameter("X-Plex-Container-Start", start.toString())
                    .addQueryParameter("X-Plex-Container-Size", HUB_PAGE.toString())
                    .build(),
            )
        require(key.startsWith("/") && !key.startsWith("//"))
        val page =
            try {
                read(base.newBuilder().addPathSegments("hubs/items").addQueryParameter("identifier", id))
            } catch (error: PlexHttpException) {
                // Plex has no items for the playlists shelf. The link alone won't do: it lists other titles for Popular.
                if (error.status != 404) throw error
                read(requireNotNull(base.resolve(key)).newBuilder())
            }
        val titles = page.rows("Metadata").copyGroups().map { it.mergedTitle() }
        val end = start + HUB_PAGE
        return LibraryPage(titles, end.takeIf { it < (page.text("totalSize")?.toIntOrNull() ?: 0) })
    }

    private var revision: Map<String, List<String?>>? = null

    @Volatile var libraryRevision = 0L
        private set

    /** Every read of the libraries also notes their change counters, and drops what an older revision cached. */
    private fun sectionRows(): List<JsonObject> {
        val rows = container(requireNotNull(base.resolve("/library/sections/all"))).rows("Directory")
        val now =
            rows.associate { row ->
                row.text("key").orEmpty() to
                    listOf("contentChangedAt", "updatedAt", "scannedAt", "title", "type").map(row::text)
            }
        val changed =
            synchronized(this) {
                val previous = revision
                revision = now
                previous != null && previous != now
            }
        if (changed) forgetLibraryCaches()
        return rows
    }

    /** The new revision makes Library read its sections again. A first playlist adds one; the last takes it away. */
    @Synchronized
    internal fun forgetCollections() {
        collectionListing = null
        libraryRevision++
    }

    private fun forgetLibraryCaches() {
        copyIndexes.clear()
        forgetCollections()
    }

    /**
     * Asks Plex to scan [section]'s folders for new, replaced and removed files, each library of a merged one.
     * Collections and playlists are not libraries, so for them this only drops the cached list.
     */
    suspend fun scanLibrary(section: LibrarySection) =
        withContext(Dispatchers.IO) {
            if (section.kind == SectionKind.Movies || section.kind == SectionKind.Shows) {
                val ids = sources(section).map { it.id }.toSet()
                for (id in ids) scan(id, null)
                for (attempt in 1..20) {
                    delay(1_500)
                    if (!scanning(ids) && attempt >= 2) break
                }
            }
            forgetLibraryCaches()
        }

    private fun scanning(sectionIds: Set<String>): Boolean =
        sectionRows().any { it.text("key") in sectionIds && it.text("refreshing") in setOf("1", "true") }

    private fun scan(
        sectionId: String,
        folder: String?,
    ) {
        require(sectionId.toIntOrNull()?.let { it > 0 } == true)
        send(
            "POST",
            base
                .newBuilder()
                .addPathSegments("library/sections")
                .addPathSegment(sectionId)
                .addPathSegment("refresh")
                .apply { folder?.let { addQueryParameter("path", it) } }
                .build(),
        )
    }

    internal fun send(
        method: String,
        url: HttpUrl,
    ) = http
        .newCall(
            Request
                .Builder()
                .url(url)
                .method(method, ByteArray(0).toRequestBody())
                .build(),
        ).execute()
        .use {
            if (!it.isSuccessful) throw PlexHttpException(it.code)
        }

    /** The folders on the server holding [row]'s files, only [partId]'s when given, or a show's folders, by library. */
    private fun folders(
        row: JsonObject,
        partId: String? = null,
    ): List<Pair<String, String>> {
        val section = row.text("librarySectionID") ?: return emptyList()
        val files =
            row
                .rows("Media")
                .flatMap { it.rows("Part") }
                .filter { partId == null || it.text("id") == partId }
                .mapNotNull { it.text("file") }
        val paths = files.map { it.substring(0, it.lastIndexOfAny(charArrayOf('/', '\\')).coerceAtLeast(0)) }
        return (paths + row.rows("Location").mapNotNull { it.text("path") })
            .filter { it.isNotBlank() }
            .distinct()
            .map { section to it }
    }

    /**
     * Asks Plex to read [id] again: its metadata from the agent, for each library copy, and its folders for
     * new or replaced files. Returns once Plex has stamped the title as updated and finished scanning, or after
     * about half a minute, whichever comes first.
     */
    suspend fun refreshTitle(id: String) =
        withContext(Dispatchers.IO) {
            val row = metadata(id).single()
            val keys = copies(row)
            val rows = listOf(row) + keys.filter { it != id }.map { metadata(it).single() }
            val folders = rows.flatMap { folders(it) }.distinct()
            for (key in keys) {
                send(
                    "PUT",
                    base
                        .newBuilder()
                        .addPathSegments("library/metadata")
                        .addPathSegment(key)
                        .addPathSegment("refresh")
                        .addQueryParameter("markUpdated", "1")
                        .build(),
                )
            }
            for ((section, folder) in folders) scan(section, folder)
            val before = row.text("updatedAt")
            val sections = folders.map { it.first }.toSet()
            for (attempt in 1..20) {
                delay(1_500)
                if (!scanning(sections) && metadata(id).single().text("updatedAt") != before) break
            }
            forgetLibraryCaches()
        }

    /**
     * Finds where [titleId]'s file [partId] lives on Plex now. Plex gives a replaced file a new part ID and a
     * file rewritten in place a new part address. Only a unique match for the selected rendition can replace it.
     * [failedKey] is the part address that just failed
     * to open: when Plex still lists it, the file is missing from disk, so Plex rescans just that file's folder
     * and this waits for the scan to settle before looking again.
     */
    suspend fun locate(
        titleId: String,
        partId: String,
        failedKey: String? = null,
        rendition: String? = null,
        guid: String? = null,
    ): Located =
        withContext(Dispatchers.IO) {
            fun look(): Pair<TitleDetails, MediaPart?>? =
                try {
                    val details = resolveTitle(titleId, guid)
                    details to
                        details.versions.mapNotNull { it.parts.singleOrNull() }.firstOrNull {
                            it.id == partId &&
                                it.titleId == details.title.id
                        }
                } catch (error: PlexHttpException) {
                    if (error.status == 404) null else throw error
                }

            fun found(
                details: TitleDetails,
                part: MediaPart?,
            ): Located {
                val chosen =
                    part ?: details.versions.mapNotNull { it.parts.singleOrNull() }.singleOrNull {
                        it.titleId == details.title.id && rendition != null && it.rendition == rendition
                    } ?: return Located.NoFile
                if (rendition != null && chosen.rendition != rendition) return Located.NoFile
                return Located.Found(details, chosen)
            }
            var (details, part) = look() ?: return@withContext Located.Gone
            if (part == null || part.key != failedKey) return@withContext found(details, part)
            val folders = folders(metadata(part.titleId ?: titleId).single(), partId)
            if (folders.isEmpty()) return@withContext Located.NoFile
            for ((section, folder) in folders) scan(section, folder)
            repeat(15) {
                delay(2_000)
                val now = look() ?: return@withContext Located.Gone
                details = now.first
                part = now.second
                if (part?.key != failedKey) {
                    val result = found(details, part)
                    if (result is Located.Found) return@withContext result
                }
                // Plex may take a moment to start scanning, so a settled library counts only after the second look.
                if (!scanning(folders.map { it.first }.toSet()) && it >= 1) return@withContext Located.NoFile
            }
            Located.NoFile
        }

    fun sections(): List<LibrarySection> =
        sectionRows().map {
            LibrarySection(
                requireNotNull(it.text("key")),
                it.text("title").orEmpty(),
                when (it.text("type")) {
                    "movie" -> SectionKind.Movies
                    "show" -> SectionKind.Shows
                    else -> SectionKind.Other
                },
            )
        }

    private val favourites = LibraryFavourites { account.favouriteLibraries(device, identifier) }

    /** Plex favourites first, then combined movie and TV views, Collections and Playlists. */
    fun browseSections(): List<LibrarySection> =
        runBlocking(Dispatchers.IO) {
            val refresh = favourites.refresh()
            val playlists = async { playlists().isNotEmpty() }
            // sections() invalidates a stale collection listing before we decide whether to show it.
            val available = sections()
            val extras =
                listOfNotNull(
                    LibrarySection(
                        COLLECTIONS,
                        "Collections",
                        SectionKind.Collections,
                    ).takeIf { collections().isNotEmpty() },
                    LibrarySection(PLAYLISTS, "Playlists", SectionKind.Playlists).takeIf { playlists.await() },
                )
            available.inBrowseOrder(favourites.order(refresh)) + extras
        }

    private data class Listing(
        val created: Long,
        val titles: List<Title>,
    )

    private var collectionListing: Listing? = null

    /**
     * Every collection that holds a title, by name. Plex keeps an empty collection for each one it
     * matched from an agent, often most of them, so those are left out. The list is fetched once in
     * one response and kept for five minutes, because Library asks for it to decide whether to show
     * the section and again to show it.
     */
    @Synchronized
    fun collections(): List<Title> {
        collectionListing?.takeIf { System.nanoTime() - it.created < 300_000_000_000L }?.let { return it.titles }
        val titles =
            container(
                requireNotNull(base.resolve("/library/all"))
                    .newBuilder()
                    .addQueryParameter("type", "18")
                    .addQueryParameter("sort", "titleSort")
                    // Summaries are most of the response; the collection's own page reads its summary.
                    .addQueryParameter("excludeFields", "summary")
                    .build(),
            ).rows("Metadata")
                .map { it.title() }
                .filter { (it.kind as? TitleKind.Collection)?.size?.let { size -> size > 0 } == true }
        collectionListing = Listing(System.nanoTime(), titles)
        return titles
    }

    /** Video playlists with at least one title, smart ones included, in the server's order. */
    fun playlists(): List<Title> =
        container(
            requireNotNull(base.resolve("/playlists"))
                .newBuilder()
                .addQueryParameter("playlistType", "video")
                .build(),
        ).rows("Metadata")
            .map { it.title() }
            .filter { (it.kind as? TitleKind.Playlist)?.size?.let { size -> size > 0 } == true }

    /** A collection or video playlist with its titles in the server's order. */
    fun group(id: String): TitleGroup {
        val row = metadata(id).single()
        val title = row.title()
        val playlist =
            when (title.kind) {
                is TitleKind.Collection -> false
                is TitleKind.Playlist -> true
                else -> throw IllegalArgumentException("Not a collection or video playlist")
            }
        val rows = groupRows(id, playlist)
        val cards = rows.groupItems()
        val editable = row.editable && (playlist || owned)
        return TitleGroup(title, cards, if (playlist) rows.map { it.title() } else cards, editable)
    }

    /** The count shown on the collection screen. Plex's listing counts the copies separately. */
    fun collectionSize(id: String): Int = groupRows(id, playlist = false).groupItems().size

    /** Queue entries are positional. Unlike the catalog, a queue must retain repeated titles. */
    fun playlistEntries(id: String): List<Title> = groupRows(id, playlist = true).map { it.title() }

    internal fun groupRows(
        id: String,
        playlist: Boolean,
    ): List<JsonObject> =
        container(
            base
                .newBuilder()
                .addPathSegments(if (playlist) "playlists" else "library/collections")
                .addPathSegment(id)
                .addPathSegment(if (playlist) "items" else "children")
                .titleFields()
                .build(),
        ).rows("Metadata")

    private fun List<JsonObject>.groupItems(): List<Title> =
        // Matched copies of one title in two libraries become one card, as in Library.
        copyGroups()
            .map { it.mergedTitle() }
            .filter { it.kind !is TitleKind.Other }
            // A playlist can list a title twice; screens key cards by title.
            .distinctBy { it.id }

    private val artworkScope = artworkScope(storageId)

    /** Only load artwork scoped to this viewer, even if an old Coil request arrives after switching. */
    fun ownsArtwork(url: HttpUrl) = url.fragment == artworkScope && url.host == base.host && url.port == base.port

    /** [artwork] scaled by Plex to fill [width] × [height] pixels, without a credential. */
    fun artworkUrl(
        artwork: Artwork,
        width: Int,
        height: Int,
    ): HttpUrl = base.artworkUrl(artwork, width, height, artworkScope)

    fun movieSections(): List<String> =
        sectionRows()
            .filter { it.text("type") == "movie" }
            .map { requireNotNull(it.text("key")) }

    fun movies(
        section: String,
        offset: Int,
        count: Int,
    ): List<Title> {
        require(offset >= 0 && count in 1..100)
        val url =
            base
                .newBuilder()
                .addPathSegments("library/sections")
                .addPathSegment(section)
                .addPathSegment("all")
                .addQueryParameter("X-Plex-Container-Start", offset.toString())
                .addQueryParameter("X-Plex-Container-Size", count.toString())
                .build()
        return container(url).rows("Metadata").map { it.title() }
    }

    internal fun metadata(
        id: String,
        children: Boolean = false,
    ): List<JsonObject> =
        container(
            base
                .newBuilder()
                .addPathSegments("library/metadata")
                .addPathSegment(id)
                .apply {
                    if (children) {
                        addPathSegment("children").titleFields()
                    } else {
                        addQueryParameter("includeChapters", "1")
                            .addQueryParameter("includeMarkers", "1")
                            .addQueryParameter("includeGuids", "1")
                    }
                }.build(),
        ).rows("Metadata")

    private data class CopyIndex(
        val groups: Map<String, List<String>>,
        val identities: Map<String, List<String>>,
    ) {
        private val created = System.nanoTime()

        val isFresh get() = System.nanoTime() - created < 300_000_000_000L

        // A rematch can invalidate a cached link before the section counters change.
        fun matches(records: List<LibraryRecord>): Boolean =
            isFresh && records.all { row -> identities[row.title.id]?.let { it == row.identities } ?: true }
    }

    private val copyIndexes = ConcurrentHashMap<String, CopyIndex>()

    /** Only identities, never progress or playable files. A real lookup joins the same per-kind compute. */
    fun prepareDetails(title: Title) {
        if (title.guid == null) return
        val kind =
            when (title.kind) {
                is TitleKind.Movie -> "movie"
                is TitleKind.Episode -> "show"
                else -> return
            }
        copyIndexes.compute(kind) { _, existing -> existing ?: readCopyIndex(kind, firstPageOnly = true) }
    }

    // Plex filters only primary GUIDs. Read secondary IDs too, without artwork, files or summaries.
    private fun copyIndex(
        kind: String,
        records: List<LibraryRecord> = emptyList(),
    ): Map<String, List<String>> =
        requireNotNull(
            copyIndexes.compute(kind) { _, previous ->
                previous?.takeIf { it.matches(records) } ?: readCopyIndex(kind)
            },
        ).groups

    private inline fun <T> libraryRecords(
        type: String,
        decode: (JsonObject) -> T,
        includeMedia: Boolean = false,
        configure: HttpUrl.Builder.(Int) -> Unit,
    ): List<T> {
        val records = mutableListOf<T>()
        val pageSize = 500
        while (true) {
            val page =
                container(
                    requireNotNull(base.resolve("/library/all"))
                        .newBuilder()
                        .addQueryParameter("type", type)
                        .titleFields(includeMedia)
                        .apply { configure(records.size) }
                        .addQueryParameter("X-Plex-Container-Start", records.size.toString())
                        .addQueryParameter("X-Plex-Container-Size", pageSize.toString())
                        .build(),
                )
            val rows = page.rows("Metadata")
            rows.mapTo(records, decode)
            val total = page.text("totalSize")?.toIntOrNull()
            if (rows.isEmpty() || (total?.let { records.size >= it } ?: (rows.size < pageSize))) break
        }
        return records
    }

    /** Every movie and show, for their artwork only. */
    fun artworkTitles(): List<Title> = listOf("1", "2").flatMap { type -> libraryRecords(type, { it.title() }) {} }

    private class CopyKey(
        row: JsonObject,
    ) {
        val id = requireNotNull(row.text("ratingKey"))
        val identities = row.identities()
    }

    private fun readCopyIndex(
        kind: String,
        firstPageOnly: Boolean = false,
    ): CopyIndex? {
        val records =
            libraryRecords(if (kind == "movie") "1" else "2", ::CopyKey) { offset ->
                // Never publish a partial graph: a later record can join two earlier groups.
                if (firstPageOnly && offset != 0) return null
                addQueryParameter(
                    "excludeFields",
                    listOf(
                        "addedAt,art,audienceRating,audienceRatingImage,chapterSource",
                        "contentRating,contentRatingAge,duration,key,lastViewedAt",
                        "librarySectionID,librarySectionKey,librarySectionTitle,loudnessAnalysisVersion",
                        "originalTitle,originallyAvailableAt,primaryExtraKey,rating,ratingImage",
                        "skipCount,slug,studio,summary,tagline,thumb,title,titleSort",
                        "updatedAt,viewCount,viewOffset,year",
                    ).joinToString(","),
                )
            }
        val groups = mutableMapOf<String, List<String>>()
        val identities = mutableMapOf<String, List<String>>()
        for (group in records.copyGroups(CopyKey::id, CopyKey::identities)) {
            if (group.size < 2) continue
            val ids = group.map(CopyKey::id)
            for (copy in group) {
                groups[copy.id] = ids
                identities[copy.id] = copy.identities
            }
        }
        return CopyIndex(groups, identities)
    }

    private fun copies(row: JsonObject): List<String> {
        val id = requireNotNull(row.text("ratingKey"))
        return when (val kind = row.text("type")) {
            "movie", "show" -> {
                if (row.identities().isEmpty()) return listOf(id)
                copyIndex(kind)[id] ?: listOf(id)
            }

            "season", "episode" -> {
                val parent = row.text("parentRatingKey") ?: return listOf(id)
                // Only shows with copies can have matching seasons or episodes in another library.
                val show = if (kind == "season") parent else row.text("grandparentRatingKey")
                if (!show.isNullOrBlank() && show !in copyIndex("show")) return listOf(id)
                val parentRow = metadata(parent).single()
                val parentType = if (kind == "season") "show" else "season"
                if (parentRow.text("type") != parentType || parentRow.text("ratingKey") != parent) return listOf(id)
                if (kind == "episode" && show != null && parentRow.text("parentRatingKey") != show) return listOf(id)
                val parents = currentCopies(parentRow).map { requireNotNull(it.text("ratingKey")) }
                if (parents.size == 1) return listOf(id)
                val siblings = parents.flatMap { metadata(it, children = true) }
                (listOf(row) + siblings).childGroups().first().map { requireNotNull(it.text("ratingKey")) }
            }

            else -> {
                listOf(id)
            }
        }
    }

    /** Include episodes or seasons that exist in only one of the matched libraries. */
    fun children(id: String): List<Title> =
        currentCopies(metadata(id).single())
            .flatMap { metadata(requireNotNull(it.text("ratingKey")), true) }
            .childGroups()
            .sortedBy { it.first().text("index")?.toIntOrNull() }
            .map { it.mergedTitle() }

    /** Every episode of show [id], including those that exist in only one of the matched libraries. */
    fun episodes(id: String): List<Title> =
        currentCopies(metadata(id).single())
            .flatMap { show ->
                val path = "/library/metadata/${requireNotNull(show.text("ratingKey"))}/allLeaves"
                container(
                    base
                        .newBuilder()
                        .encodedPath(path)
                        .titleFields()
                        .build(),
                ).rows("Metadata")
            }.childGroups()
            .sortedWith(
                compareBy(
                    { it.first().text("parentIndex")?.toIntOrNull() },
                    { it.first().text("index")?.toIntOrNull() },
                ),
            ).map { it.mergedTitle() }

    /**
     * The episode after [id] in its show: the next in its season, else the first of the next season.
     * After a file that spans several episodes, that is the one after its last.
     * Specials follow only specials. Null for the last episode or a title that is not an episode.
     *
     * Plex can also list one file under each episode it holds. With [played], episodes for which [select] picks
     * that same whole file are passed over, and so are those listing exactly the files [id] does, whichever copy
     * plays. One with a [place] to resume, another file or no clear choice is not.
     */
    fun nextEpisode(
        id: String,
        played: MediaPart? = null,
        place: (TitleDetails) -> Long = { it.title.offsetMs },
        select: (TitleDetails) -> MediaPart? = TitleDetails::onlyPart,
    ): Title? {
        var next = episodeAfter(id)
        while (next != null && played?.wholeFile != null) {
            val details = details(next.id)
            val placeMs = place(details)
            val repeats =
                select(details)?.repeats(played, placeMs) == true ||
                    (placeMs <= 0 && details.versions.size > 1 && details.sameFiles(details(id)))
            if (!repeats) break
            next = episodeAfter(next.id)
        }
        return next
    }

    /**
     * Whether [next] would play again the file that [finished] just played. Plex doesn't say which version was
     * watched, so both must list exactly the same files. False when the server can't be asked.
     */
    fun repeats(
        finished: Title,
        next: Title,
    ): Boolean {
        // One file has one length, so most episodes need no further request.
        if (!finished.watched || finished.durationMs != next.durationMs) return false
        return try {
            val details = details(next.id)
            details.title.offsetMs <= 0 && details.sameFiles(details(finished.id))
        } catch (_: IOException) {
            false
        }
    }

    /** What to keep with [partId] of [titleId], saved earlier. Null when the server refuses or no longer lists it. */
    fun savedFile(
        titleId: String,
        partId: String,
    ): SavedFile? {
        try {
            val details = details(titleId)
            val part = details.versions.mapNotNull { it.parts.singleOrNull() }.find { it.id == partId } ?: return null
            return SavedFile(details.owner(part), part, details.wholeFiles, nextEpisode(titleId, part))
        } catch (_: PlexHttpException) {
            return null
        }
    }

    private fun episodeAfter(id: String): Title? {
        val episode = metadata(id).single()
        if (episode.text("type") != "episode") return null
        val season = episode.text("parentRatingKey") ?: return null
        val index = (episode.title().kind as TitleKind.Episode).let { it.episodeEnd ?: it.episode } ?: return null
        children(season).firstOrNull { ((it.kind as? TitleKind.Episode)?.episode ?: -1) > index }?.let { return it }
        val seasonIndex = episode.text("parentIndex")?.toIntOrNull() ?: return null
        val show = episode.text("grandparentRatingKey") ?: return null
        if (seasonIndex == 0) return null
        val nextSeason =
            children(show).firstOrNull { ((it.kind as? TitleKind.Season)?.index ?: -1) > seasonIndex } ?: return null
        return children(nextSeason.id).minByOrNull { (it.kind as? TitleKind.Episode)?.episode ?: Int.MAX_VALUE }
    }

    /** [id]'s trailers and other extras, grouped by kind with trailers first, in the server's order within a kind. */
    fun extras(id: String): List<Extra> =
        container(
            base
                .newBuilder()
                .addPathSegments("library/metadata")
                .addPathSegment(id)
                .addPathSegment("extras")
                .build(),
        ).rows("Metadata")
            .filter { !it.text("ratingKey").isNullOrBlank() && !it.text("title").isNullOrBlank() }
            .map { it.extra() }
            .sortedBy { it.kind }

    /**
     * Movies and shows this viewer last played, latest first. This reads their own watch state. The server's history
     * would show an owner what everyone else played.
     */
    fun recentlyPlayed(): List<Title> =
        sectionRows()
            .filter { it.text("type") in setOf("movie", "show") }
            .flatMap { section ->
                container(
                    base
                        .newBuilder()
                        .addPathSegments("library/sections")
                        .addPathSegment(requireNotNull(section.text("key")))
                        .addPathSegment("all")
                        .addQueryParameter("sort", "lastViewedAt:desc")
                        .addQueryParameter("X-Plex-Container-Start", "0")
                        .addQueryParameter("X-Plex-Container-Size", "10")
                        .titleFields()
                        .build(),
                ).rows("Metadata")
            }.map { it.title() }
            .filter { it.lastViewedAtMs != null }
            .distinctBy { it.id }
            .sortedByDescending { it.lastViewedAtMs }

    /**
     * Movies and shows in this server's libraries that Plex relates to [id]: similar titles first, then
     * those that share a director or actor. Matched copies are one title, and [id]'s own copies are left out.
     */
    fun related(id: String): List<Title> =
        container(
            base
                .newBuilder()
                .addPathSegments("hubs/metadata")
                .addPathSegment(id)
                .addPathSegment("related")
                .addQueryParameter("count", "20")
                .titleFields()
                .build(),
        ).rows("Hub")
            .sortedByDescending { it.text("hubIdentifier")?.endsWith(".similar") == true }
            .flatMap { it.rows("Metadata") }
            .filter { it.text("type") in setOf("movie", "show") && !it.text("ratingKey").isNullOrBlank() }
            .copyGroups()
            .filter { copies -> copies.none { it.text("ratingKey") == id } }
            .map { it.mergedTitle() }
            .distinctBy { it.id }
            .take(20)

    /**
     * Up to [count] trailers that Plex picks to play before film [id], for [extraStream]. A trailer has no age rating
     * to hold against a restricted viewer's limits, so they get none.
     */
    fun trailersBefore(
        id: String,
        count: Int,
    ): List<Title> {
        if (account.isRestricted()) return emptyList()
        val url =
            base
                .newBuilder()
                .addPathSegment("playQueues")
                .addQueryParameter("type", "video")
                .addQueryParameter(
                    "uri",
                    "server://$identifier/com.plexapp.plugins.library/library/metadata/$id",
                ).addQueryParameter("extrasPrefixCount", count.toString())
                .build()
        return container(url, "POST").rows("Metadata").filter { it.text("type") == "clip" }.take(count).map {
            it.title()
        }
    }

    /** The theme of show [id], for [calls], or null when Plex has none. */
    fun themeMusic(id: String): HttpUrl? =
        metadata(id)
            .single()
            .text("theme")
            ?.takeIf { it.startsWith("/library/metadata/") }
            ?.let(base::resolve)

    /**
     * The widest single-file version of extra [id]. A file beside the title plays from the server. Plex
     * answers an online trailer with a redirect to its video host, which gets no credential, so [ExtraStream.url]
     * is that host's address and [ExtraStream.calls] a client that never sends the token.
     */
    fun extraStream(id: String): ExtraStream {
        val row = metadata(id).single()
        require(row.text("type") == "clip")
        val key =
            requireNotNull(
                row
                    .rows("Media")
                    .filter { it.rows("Part").size == 1 }
                    .maxBy { it.text("width")?.toIntOrNull() ?: 0 }
                    .rows("Part")
                    .single()
                    .text("key"),
            )
        val url = requireNotNull(base.resolve(key))
        require(url.host == base.host && url.port == base.port)
        if (url.encodedPath.startsWith("/library/parts/")) return ExtraStream(row.title(), url, http)
        require(url.encodedPath.startsWith("/services/iva/assets/"))
        val host =
            http.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (response.code !in 300..399) throw PlexHttpException(response.code)
                response.header("Location")?.toHttpUrlOrNull()?.takeIf { it.isHttps }
            }
        return ExtraStream(row.title(), requireNotNull(host) { "Extra redirect without an HTTPS location" }, open)
    }

    /**
     * The episode of show [id] viewed most recently in any library copy of it: one in progress in any season,
     * else the latest regular episode, leaving out Specials. Null when none has been viewed. Reads one row,
     * or two when the latest is a finished special, never the whole series.
     */
    fun lastViewedEpisode(id: String): Title? {
        // Opening the show's details has just built the copy index when the show has copies; never scan for it here.
        val copies = copyIndexes["show"]?.takeIf(CopyIndex::isFresh)?.groups?.get(id) ?: listOf(id)
        val shows = copies.joinToString(",")

        // Plex stamps matched copies with the same time, and copies can number seasons differently, so a tie
        // goes to the copy being opened, whose seasons the page shows.
        fun latest(regular: Boolean): Title? {
            val rows =
                container(
                    requireNotNull(base.resolve("/library/all"))
                        .newBuilder()
                        .addQueryParameter("type", "4")
                        .addQueryParameter("show.id", shows)
                        // Plex's filter operators sit in the parameter name: `lastViewedAt>>=0`, `season.index!=0`.
                        .addEncodedQueryParameter("lastViewedAt>>", "0")
                        .apply { if (regular) addEncodedQueryParameter("season.index!", "0") }
                        .addQueryParameter("sort", "lastViewedAt:desc")
                        .addQueryParameter("excludeElements", "Media,Role,Director,Writer,Producer,Image,Rating,Guid")
                        .addQueryParameter("X-Plex-Container-Start", "0")
                        .addQueryParameter("X-Plex-Container-Size", copies.size.toString())
                        .build(),
                ).rows("Metadata")
            val top = rows.firstOrNull() ?: return null
            return (
                rows.firstOrNull {
                    it.text("grandparentRatingKey") == id && it.text("lastViewedAt") == top.text("lastViewedAt")
                } ?: top
            ).title()
        }
        val last = latest(regular = false) ?: return null
        val special = (last.kind as? TitleKind.Episode)?.season == 0
        return if (special && last.offsetMs <= 0) latest(regular = true) else last
    }

    /** A new rating key is safe only when Plex identifies exactly one matching movie or episode. */
    fun resolveTitle(
        id: String,
        guid: String?,
    ): TitleDetails {
        val reusedKey =
            try {
                val current = details(id)
                if (guid == null || current.title.guid == guid) return current
                true
            } catch (error: PlexHttpException) {
                if (error.status != 404 || guid == null || error.conflictingTitle) throw error
                false
            }
        val type =
            when (guid.substringBeforeLast('/')) {
                "plex://movie" -> "1"
                "plex://episode" -> "4"
                else -> throw PlexHttpException(404, conflictingTitle = true)
            }
        val url =
            requireNotNull(base.resolve("/library/all"))
                .newBuilder()
                .addQueryParameter("type", type)
                .addQueryParameter("guid", guid)
                .addQueryParameter("X-Plex-Container-Size", "2")
                .build()
        // Once Plex has identified a different title at this key, a later failure cannot make the old key safe.
        try {
            val matches = container(url).rows("Metadata")
            val match = matches.singleOrNull()?.takeIf { it.text("guid") == guid }
            val key = match?.text("ratingKey") ?: throw PlexHttpException(404, conflictingTitle = matches.isNotEmpty())
            return details(key).takeIf { it.title.guid == guid }
                ?: throw PlexHttpException(404, conflictingTitle = true)
        } catch (error: IOException) {
            if (!reusedKey || error is PlexSignInRequired) throw error
            val status = (error as? PlexHttpException)?.status ?: 404
            throw PlexHttpException(status, conflictingTitle = true).apply { initCause(error) }
        }
    }

    // One pair of optional preferences per connection, shared by parallel season downloads.
    private val completion by lazy {
        fun preference(id: String): Int? =
            try {
                val url = requireNotNull(base.resolve("/:/prefs/get")).newBuilder().addQueryParameter("id", id).build()
                val call = http.newCall(Request.Builder().url(url).build())
                call.timeout().timeout(4, TimeUnit.SECONDS)
                call
                    .container()
                    .rows("Setting")
                    .singleOrNull { it.text("id") == id }
                    ?.text("value")
                    ?.toIntOrNull()
            } catch (error: PlexHttpException) {
                // A shared viewer may not have permission to read preferences.
                if (error.status != 403 && error.status != 404) throw error
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        VideoCompletion(preference("LibraryVideoPlayedThreshold"), preference("LibraryVideoPlayedAtBehaviour"))
    }

    fun details(id: String): TitleDetails {
        try {
            val records = metadata(id)
            val row = records.singleOrNull() ?: throw PlexHttpException(404, conflictingTitle = records.isNotEmpty())
            val key = row.text("ratingKey") ?: throw IOException("Missing Plex title identifier")
            if (key != id) throw PlexHttpException(404, conflictingTitle = true)
            val settings =
                try {
                    completion
                } catch (_: IOException) {
                    // Keep the place without guessing a finish. A failed lazy read retries on the next details call.
                    null
                }
            return row.details(currentCopies(row), settings)
        } catch (_: IllegalArgumentException) {
            // Missing fields and invalid numbers in a successful response are server failures too.
            throw IOException("Invalid Plex title metadata")
        }
    }

    // An index entry can outlive a rescan. Recheck identities before merging files or writing progress.
    internal fun currentCopies(row: JsonObject): List<JsonObject> {
        val id = requireNotNull(row.text("ratingKey"))
        val rows =
            listOf(row) +
                copies(row).filter { it != id }.flatMap {
                    try {
                        metadata(it)
                    } catch (error: PlexHttpException) {
                        if (error.status != 404) throw error
                        copyIndexes.clear()
                        emptyList()
                    }
                }
        if (rows.size == 1) return rows
        val matches = rows.childGroups().first()
        if (matches.size != rows.size) copyIndexes.clear()
        return matches
    }

    fun report(
        title: Title,
        positionMs: Long,
        state: PlayState,
        sessionId: String,
    ) {
        require(positionMs in 0..title.durationMs)
        if (state != PlayState.PLAYING) {
            val row = metadata(title.id).single()
            if (title.guid != null &&
                title.guid != row.text("guid")
            ) {
                throw IOException("Title changed before reporting progress")
            }
            // Another cut keeps its own place.
            for (other in currentCopies(row).cuts(JsonObject::title).first().drop(1)) {
                val copy = other.title()
                sendTimeline(copy, positionMs.coerceAtMost(copy.durationMs), state, "$sessionId-${copy.id}")
            }
        }
        sendTimeline(title, positionMs, state, sessionId)
        if (state != PlayState.PLAYING) timelineChanges.tryEmit(Unit)
    }

    /**
     * Updates [title] and its copies in other libraries, which also clears their bookmarks. Plex ignores
     * a session's first timeline past 90%, which is what a bookmark synced after being offline sends.
     *
     * Copies with one GUID and edition share a play count, so writing through each of them would count one viewing
     * twice. Finishing a film counts for the cut that played; [everyCut] is for a viewer marking the title.
     */
    fun setWatched(
        title: Title,
        watched: Boolean,
        everyCut: Boolean = true,
    ): List<String> {
        val row = metadata(title.id).single()
        if (title.guid != null &&
            title.guid != row.text("guid")
        ) {
            throw IOException("Title changed before updating watched state")
        }
        val affected = mutableListOf<String>()
        val keys = mutableListOf<String>()
        val shared = mutableSetOf<String>()
        val copies = currentCopies(row)
        for (copy in if (everyCut) copies else copies.cuts(JsonObject::title).first()) {
            val key = requireNotNull(copy.text("ratingKey"))
            val leaves =
                when (title.kind) {
                    is TitleKind.Show, is TitleKind.Season -> {
                        val children = if (title.kind is TitleKind.Show) "allLeaves" else "children"
                        val url =
                            base
                                .newBuilder()
                                .addPathSegments("library/metadata")
                                .addPathSegment(key)
                                .addPathSegment(
                                    children,
                                ).addQueryParameter("excludeElements", "Media,Image,Role,Genre,Rating")
                                .build()
                        container(url).rows("Metadata")
                    }

                    else -> {
                        listOf(copy)
                    }
                }.associate {
                    val id = requireNotNull(it.text("ratingKey"))
                    id to (it.text("guid") ?: id) + "\u0000" + it.text("editionTitle").orEmpty()
                }
            affected += leaves.keys
            // A library can hold episodes the others lack. Write the whole copy only if it repeats none.
            val fresh = leaves.filterValues { it !in shared }
            keys += if (fresh.size == leaves.size) listOf(key) else fresh.keys
            shared += leaves.values
        }
        val path = if (watched) "/:/scrobble" else "/:/unscrobble"
        for (key in keys) {
            val url =
                requireNotNull(base.resolve(path))
                    .newBuilder()
                    .addQueryParameter("identifier", "com.plexapp.plugins.library")
                    .addQueryParameter("key", key)
                    .build()
            http
                .newCall(
                    Request
                        .Builder()
                        .url(url)
                        .put(ByteArray(0).toRequestBody())
                        .build(),
                ).execute()
                .use {
                    if (!it.isSuccessful) throw IOException("Scrobble returned HTTP ${it.code}")
                }
        }
        timelineChanges.tryEmit(Unit)
        return affected
    }

    /** Rates [title] and its copies in other libraries for this viewer. Null takes the rating away. */
    fun rate(
        title: Title,
        stars: Int?,
    ) {
        require(stars == null || stars in 1..STARS)
        val row = metadata(title.id).single()
        if (title.guid != null && title.guid != row.text("guid")) throw IOException("Title changed before rating")
        for (copy in currentCopies(row)) {
            val url =
                requireNotNull(base.resolve("/:/rate"))
                    .newBuilder()
                    .addQueryParameter("identifier", "com.plexapp.plugins.library")
                    .addQueryParameter("key", copy.text("ratingKey"))
                    .addQueryParameter("rating", (stars?.times(10 / STARS) ?: -1).toString())
                    .build()
            http
                .newCall(
                    Request
                        .Builder()
                        .url(url)
                        .put(ByteArray(0).toRequestBody())
                        .build(),
                ).execute()
                .use { if (!it.isSuccessful) throw PlexHttpException(it.code) }
        }
    }

    /** Takes [title] and its copies off Continue Watching. Plex keeps the place, and playing it again brings it back. */
    fun removeFromContinueWatching(title: Title) {
        for (copy in currentCopies(metadata(title.id).single())) {
            val url =
                requireNotNull(base.resolve("/actions/removeFromContinueWatching"))
                    .newBuilder()
                    .addQueryParameter("ratingKey", copy.text("ratingKey"))
                    .build()
            http
                .newCall(
                    Request
                        .Builder()
                        .url(url)
                        .put(ByteArray(0).toRequestBody())
                        .build(),
                ).execute()
                .use { if (!it.isSuccessful) throw PlexHttpException(it.code) }
        }
        timelineChanges.tryEmit(Unit)
    }

    private fun sendTimeline(
        title: Title,
        positionMs: Long,
        state: PlayState,
        sessionId: String,
    ) {
        val url =
            requireNotNull(
                base.resolve("/:/timeline"),
            ).newBuilder()
                .addQueryParameter(
                    "ratingKey",
                    title.id,
                ).addQueryParameter(
                    "key",
                    "/library/metadata/${title.id}",
                ).addQueryParameter(
                    "state",
                    state.name.lowercase(),
                ).addQueryParameter(
                    "time",
                    positionMs.toString(),
                ).addQueryParameter("duration", title.durationMs.toString())
                .build()
        http
            .newCall(
                Request
                    .Builder()
                    .url(
                        url,
                    ).header("X-Plex-Session-Identifier", sessionId)
                    .post(ByteArray(0).toRequestBody())
                    .build(),
            ).execute()
            .use {
                if (!it.isSuccessful) throw IOException("Timeline returned HTTP ${it.code}")
            }
    }
}

private val tagFilter = Regex("[a-z]+=\\d+")
private val searchableKinds = setOf("movie", "show", "episode")
private val accents = Regex("\\p{Mn}+")
private val wordBreaks = Regex("[^\\p{L}\\p{N}]+")

/**
 * Whether a title answers a search as typed: every [wanted] word starts a word of the title, or of
 * its original title, ignoring case and accents. Punctuation is ignored too, so "911" finds "9-1-1".
 */
private fun matchesQuery(
    wanted: List<String>,
    vararg titles: String?,
): Boolean =
    titles.filterNotNull().any { title ->
        val words = searchWords(title)
        wanted.all { w -> words.any { it.startsWith(w) } } ||
            words.joinToString("").startsWith(wanted.joinToString(""))
    }

private fun searchWords(text: String): List<String> =
    java.text.Normalizer
        .normalize(text.lowercase(), java.text.Normalizer.Form.NFKD)
        .replace(accents, "")
        .split(wordBreaks)
        .filter { it.isNotEmpty() }
