package com.sammykins.player.plex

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

/** One authenticated viewer's resource listing. A new listing or viewer retires the old routes. */
class PlexDirectory internal constructor(
    val choices: List<ServerChoice>,
    private val member: String?,
) {
    private val latest = mutableMapOf<PlexScope, Discovery>()
    private val pending = mutableMapOf<PlexScope, Any>()
    private var closed = false
    private val labels = choices.associate { scope(it) to it.name }.serverLabels()
    private val mutableListing = MutableStateFlow(PlexListing(labels, emptyMap()))
    val listing = mutableListing.asStateFlow()

    fun scope(choice: ServerChoice): PlexScope {
        require(choice in choices)
        return PlexScope(choice.identifier, member)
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
        latest[scope] = Discovery.Unavailable(scope, labels.getValue(scope), cause)
        mutableListing.value = PlexListing(labels, latest.toMap())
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
            val failures =
                included.mapNotNull { (scope, name) ->
                    val cause = (results[scope] as? Discovery.Unavailable)?.cause ?: return@mapNotNull null
                    if (cause is PlexSignInRequired ||
                        (cause is PlexHttpException && cause.status in setOf(401, 403, 498))
                    ) {
                        "Can’t access $name"
                    } else {
                        "$name is offline"
                    }
                }
            return PlexShelf(sources, failures, included.keys.any { it !in results })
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
        val name: String

        data class Online(
            override val scope: PlexScope,
            override val name: String,
            val server: PlexServer,
        ) : Discovery

        data class Unavailable(
            override val scope: PlexScope,
            override val name: String,
            val cause: IOException,
        ) : Discovery
    }

    /** Emit each server as it answers, ignoring even buffered replies from a retired route. */
    fun discover(except: PlexServer? = null): Flow<Discovery> =
        channelFlow {
            for (choice in choices) {
                if (except != null && server(scope(choice)) === except) continue
                launch(Dispatchers.IO) {
                    runInterruptible { probe(choice) }?.let { send(it) }
                }
            }
        }.filter { synchronized(this) { latest[it.scope] === it } }

    private fun probe(choice: ServerChoice): Discovery? {
        val scope = scope(choice)
        val attempt = Any()
        val previous =
            synchronized(this) {
                if (closed) return null
                pending[scope] = attempt
                server(scope)
            }
        val result =
            try {
                // /identity is public. Verify access before publishing even the preferred server.
                val candidate = choice.reconnect(scope.storageId, previous)
                if (synchronized(this) { pending[scope] !== attempt }) return null
                candidate.sections()
                Discovery.Online(scope, choice.name, candidate)
            } catch (error: IOException) {
                Discovery.Unavailable(scope, choice.name, error)
            } catch (error: IllegalArgumentException) {
                Discovery.Unavailable(scope, choice.name, IOException("Invalid Plex library response", error))
            }
        return synchronized(this) {
            // A slower success must not undo a newer denial or a viewer change.
            if (!pending.remove(scope, attempt)) return null
            if (latest.put(scope, result) != result) {
                mutableListing.value = PlexListing(labels, latest.toMap())
            }
            result
        }
    }
}

fun PlexAccount.directory(member: String?): PlexDirectory = PlexDirectory(servers(), member)
