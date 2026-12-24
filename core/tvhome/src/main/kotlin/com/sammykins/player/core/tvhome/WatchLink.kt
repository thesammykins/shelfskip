package com.sammykins.player.core.tvhome

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.sammykins.player.model.PlaybackQuality
import com.sammykins.player.model.TitleDetails
import com.sammykins.player.plex.PlexItemId
import com.sammykins.player.plex.PlexScope
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A link contains only a server/title pair. Never trust a position or a media URL from an intent.
 * `continue` resumes the title from the launcher; `details` only opens its Details, as the box gate does.
 */
class WatchLink private constructor(
    val item: PlexItemId,
    val opensPlayer: Boolean,
) {
    val serverId: String get() = item.scope.storageId
    val titleId: String get() = item.titleId

    data class Resume(
        val titleId: String,
        val partId: String,
        val positionMs: Long,
        val details: TitleDetails,
    )

    suspend fun resolve(
        server: PlexServer,
        quality: PlaybackQuality,
    ): Resume? =
        withContext(Dispatchers.IO) {
            if (!item.belongsTo(server)) return@withContext null
            val details = server.details(titleId)
            val part = quality.preferred(details) ?: return@withContext null
            val title = details.cut(part.titleId).title
            val position = title.offsetMs.takeIf { it in 1 until title.durationMs } ?: return@withContext null
            Resume(part.titleId ?: titleId, part.id, position, details)
        }

    companion object {
        private const val SCHEME = "notinfuse"
        private const val HOST = "continue"
        private const val DETAILS_HOST = "details"
        private val title = Regex("[0-9]{1,20}")

        internal fun uri(
            serverId: String,
            titleId: String,
            host: String = HOST,
        ): Uri =
            Uri
                .Builder()
                .scheme(SCHEME)
                .authority(host)
                .appendPath(serverId)
                .appendPath(titleId)
                .build()

        internal fun read(uri: Uri): WatchLink? {
            val host = uri.encodedAuthority ?: return null
            if (uri.scheme != SCHEME || host !in setOf(HOST, DETAILS_HOST)) return null
            if (uri.query != null || uri.fragment != null) return null
            val segments = uri.pathSegments
            if (segments.size != 2 || !title.matches(segments[1])) return null
            val scope = PlexScope.read(segments[0]) ?: return null
            return WatchLink(PlexItemId(scope, segments[1]), host == HOST)
                .takeIf { uri == uri(it.serverId, it.titleId, host) }
        }

        fun from(intent: Intent): WatchLink? = intent.data?.takeIf { intent.action == Intent.ACTION_VIEW }?.let(::read)

        internal fun intentUri(
            context: Context,
            serverId: String,
            titleId: String,
        ): Uri =
            Uri.parse(
                Intent(Intent.ACTION_VIEW, uri(serverId, titleId))
                    .setPackage(context.packageName)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                    ).toUri(Intent.URI_INTENT_SCHEME),
            )
    }
}
