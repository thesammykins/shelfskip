package com.sammykins.player.plex

import com.sammykins.player.model.ServerStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl
import java.io.IOException
import kotlin.time.Duration

/** One authenticated viewer's resource listing. A new listing or viewer retires the old routes. */
class PlexDirectory internal constructor(
    private val granted: List<ServerChoice>,
    private val member: String?,
    off: Set<PlexScope>,
) {
    private val latest = mutableMapOf<PlexScope, Discovery>()
    private val pending = mutableMapOf<PlexScope, Any>()
    private var closed = false

    /** Every server this viewer can use, on or off. A name keeps its number when another server is turned off. */
    val names: Map<PlexScope, String> = granted.associate { scope(it) to it.name }.serverLabels()

    /** Servers the viewer turned off. Never contact one. */
    @Volatile
    var off: Set<PlexScope> = usable(off)
        private set
    private val mutableListing = MutableStateFlow(PlexListing(names - this.off, emptyMap()))
    val listing = mutableListing.asStateFlow()

    /** The servers that are on. */
    val choices: List<ServerChoice> get() = granted.filter { scope(it) !in off }

    fun scope(choice: ServerChoice): PlexScope {
        require(choice in granted)
        return PlexScope(choice.identifier, member)
    }

    // One server always stays on, even when the account loses the others.
    private fun usable(off: Set<PlexScope>) = off.intersect(names.keys).takeIf { it.size < names.size }.orEmpty()

    /** Retires the routes of [servers] at once, and drops any check still under way. */
    @Synchronized
    fun turnOff(servers: Set<PlexScope>) {
        if (closed) return
        off = usable(servers)
        pending -= off
        latest -= off
        publish()
    }

    private fun publish() {
        mutableListing.value = PlexListing(names - off, latest.toMap())
    }

    /** Only resolve a published route. Never switch viewer or use the preferred machine as a fallback. */
    @Synchronized
    fun server(scope: PlexScope): PlexServer? = (latest[scope] as? Discovery.Online)?.server

    @Synchronized
    fun artworkServer(url: HttpUrl): PlexServer? =
        latest.values.firstNotNullOfOrNull { (it as? Discovery.Online)?.server?.takeIf { s -> s.ownsArtwork(url) } }

    @Synchronized
    fun close() {
        closed = true
        pending.clear()
        latest.clear()
        mutableListing.value = PlexListing(emptyMap(), emptyMap())
    }

    /** A page can fail between discovery checks. A superseded connection can't evict its replacement. */
    @Synchronized
    internal fun unavailable(
        server: PlexServer,
        cause: IOException,
    ) {
        val scope = PlexScope.read(server.storageId) ?: return
        if (server(scope) !== server) return
        pending.remove(scope)
        latest[scope] = Discovery.Unavailable(scope, cause)
        publish()
    }

    inner class PlexListing internal constructor(
        val names: Map<PlexScope, String>,
        private val results: Map<PlexScope, Discovery>,
    ) {
        fun shelf(selected: PlexScope?): PlexShelf {
            val included = names.filterKeys { selected == null || it == selected }
            val sources =
                included.mapNotNull { (scope, name) ->
                    val online = results[scope] as? Discovery.Online ?: return@mapNotNull null
                    PlexSource(online.server, name, this@PlexDirectory)
                }
            return PlexShelf(sources, included.keys.any { it !in results }, included.keys.map { it.storageId }.sorted())
        }

        /** Every server that has nothing to show, by storage ID. */
        val statuses: Map<String, ServerStatus>
            get() =
                names.keys
                    .mapNotNull { scope ->
                        val status =
                            when (val result = results[scope]) {
                                null -> ServerStatus.Connecting
                                is Discovery.Online -> return@mapNotNull null
                                is Discovery.Unavailable -> result.cause.status
                            }
                        scope.storageId to status
                    }.toMap()

        private val IOException.status
            get() =
                if (this is PlexSignInRequired || (this is PlexHttpException && status in setOf(401, 403, 498))) {
                    ServerStatus.NoAccess
                } else {
                    ServerStatus.NotResponding
                }
    }

    /** Connecting the preferred server must not wait for the others. */
    fun connect(choice: ServerChoice): PlexServer =
        when (val result = probe(choice)) {
            is Discovery.Online -> result.server
            is Discovery.Unavailable -> throw result.cause
            null -> throw PlexSignInRequired()
        }

    sealed interface Discovery {
        val scope: PlexScope

        data class Online(
            override val scope: PlexScope,
            val server: PlexServer,
        ) : Discovery

        data class Unavailable(
            override val scope: PlexScope,
            val cause: IOException,
        ) : Discovery
    }

    /** Emit each server as it answers, ignoring even buffered replies from a retired route. A silent one gets [PATIENCE]. */
    fun discover(except: PlexServer? = null): Flow<Discovery> =
        channelFlow {
            for (choice in choices) {
                if (except != null && server(scope(choice)) === except) continue
                launch(Dispatchers.IO) {
                    runInterruptible { probe(choice, PATIENCE) }?.let { send(it) }
                }
            }
        }.filter { synchronized(this) { latest[it.scope] === it } }

    private fun probe(
        choice: ServerChoice,
        patience: Duration = Duration.ZERO,
    ): Discovery? {
        val scope = scope(choice)
        val attempt = Any()
        val previous =
            synchronized(this) {
                if (closed || scope in off) return null
                pending[scope] = attempt
                server(scope)
            }
        val until = System.nanoTime() + patience.inWholeNanoseconds
        var result: Discovery
        while (true) {
            result =
                try {
                    // /identity is public. Verify access before publishing even the preferred server.
                    val candidate = choice.reconnect(scope.storageId, previous)
                    if (synchronized(this) { pending[scope] !== attempt }) return null
                    candidate.sections()
                    Discovery.Online(scope, candidate)
                } catch (error: IOException) {
                    if (error.silent && System.nanoTime() < until) {
                        if (synchronized(this) { pending[scope] !== attempt }) return null
                        continue
                    }
                    Discovery.Unavailable(scope, error)
                } catch (error: IllegalArgumentException) {
                    Discovery.Unavailable(scope, IOException("Invalid Plex library response", error))
                }
            break
        }
        return synchronized(this) {
            // A slower success must not undo a newer denial or a viewer change.
            if (!pending.remove(scope, attempt)) return null
            if (latest.put(scope, result) != result) publish()
            result
        }
    }
}

fun PlexAccount.directory(
    member: String?,
    off: Set<PlexScope> = emptySet(),
): PlexDirectory = PlexDirectory(servers(), member, off)
