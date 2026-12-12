package com.sammykins.player.core.tvhome

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.tv.TvContract.PreviewPrograms
import android.media.tv.TvContract.WatchNextPrograms
import android.net.Uri
import android.provider.BaseColumns
import android.util.Log
import androidx.tvprovider.media.tv.Channel
import androidx.tvprovider.media.tv.ChannelLogoUtils
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.TvContractCompat.Channels
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import com.sammykins.player.plex.PlexServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/** Plex owns the list. The launcher owns whether and where either surface appears. */
class TvHome(
    private val context: Context,
) {
    private val selected = MutableSharedFlow<PlexServer?>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val refresh =
        MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val artwork = LauncherArtwork(context)
    private val resolver = context.contentResolver

    init {
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) {
            CoroutineScope(Dispatchers.IO).launch {
                selected.collectLatest { server ->
                    safely { reconcile(WatchNextPrograms.CONTENT_URI, server) }
                    safely {
                        previewChannel()?.let {
                            reconcile(
                                TvContractCompat.buildPreviewProgramsUriForChannel(it),
                                server,
                                channel = it,
                            )
                        }
                    }
                    if (server == null) {
                        safely { artwork.retain(emptySet()) }
                    } else {
                        merge(refresh, server.viewingProgressChanges)
                            .onStart { emit(Unit) }
                            .collect { safely { publish(server) } }
                    }
                }
            }
        }
    }

    fun connect(server: PlexServer?) {
        selected.tryEmit(server)
    }

    fun refresh() {
        refresh.tryEmit(Unit)
    }

    private fun publish(server: PlexServer) {
        val candidates =
            server.continueWatching().filter { title ->
                title.offsetMs in 1 until title.durationMs &&
                    (title.kind is TitleKind.Movie || title.kind is TitleKind.Episode) &&
                    WatchLink.read(WatchLink.uri(server.storageId, title.id)) != null
            }
        val used = mutableSetOf<Uri>()
        val cards =
            candidates.distinctBy { it.id }.take(12).map { title ->
                Card(title, artwork.poster(server, title)?.also(used::add))
            }
        safely { reconcile(WatchNextPrograms.CONTENT_URI, server, cards) }
        safely {
            val channel = previewChannel() ?: if (cards.isEmpty()) null else createChannel()
            if (channel !=
                null
            ) {
                reconcile(TvContractCompat.buildPreviewProgramsUriForChannel(channel), server, cards, channel)
            }
        }
        artwork.retain(used)
    }

    private fun previewChannel(): Long? =
        resolver
            .query(
                Channels.CONTENT_URI,
                arrayOf("_id", Channels.COLUMN_INTERNAL_PROVIDER_ID),
                null,
                null,
                null,
            )?.use {
                while (it.moveToNext()) {
                    if (it.getString(1) == CHANNEL_KEY) return it.getLong(0)
                }
                null
            }

    private fun createChannel(): Long? {
        val launch =
            Intent.makeMainActivity(
                context.packageManager.getLeanbackLaunchIntentForPackage(context.packageName)?.component
                    ?: return null,
            )
        val values =
            Channel
                .Builder()
                .setType(Channels.TYPE_PREVIEW)
                .setDisplayName(context.getString(R.string.tvhome_continue_watching))
                .setInternalProviderId(CHANNEL_KEY)
                .setAppLinkIntentUri(Uri.parse(launch.toUri(Intent.URI_INTENT_SCHEME)))
                .build()
                .toContentValues()
        val uri = resolver.insert(Channels.CONTENT_URI, values) ?: return null
        val channel = ContentUris.parseId(uri)
        val logo = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
        val icon = context.applicationInfo.loadIcon(context.packageManager)
        icon.setBounds(0, 0, logo.width, logo.height)
        icon.draw(Canvas(logo))
        if (!ChannelLogoUtils.storeChannelLogo(context, channel, logo)) {
            resolver.delete(uri, null, null)
            return null
        }
        TvContractCompat.requestChannelBrowsable(context, channel)
        return channel
    }

    private fun reconcile(
        table: Uri,
        server: PlexServer?,
        cards: List<Card>? = null,
        channel: Long? = null,
    ) {
        val preview = channel != null
        val fields =
            if (preview) {
                PROGRAM_FIELDS + PreviewPrograms.COLUMN_WEIGHT
            } else {
                PROGRAM_FIELDS + WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS
            }
        val remaining =
            cards
                .orEmpty()
                .mapIndexed { index, card ->
                    WatchLink.uri(checkNotNull(server).storageId, card.title.id).toString() to
                        (index to card)
                }.toMap()
                .toMutableMap()
        resolver.query(table, fields, null, null, null)?.use { rows ->
            while (rows.moveToNext()) {
                val key = rows.getString(1) ?: continue
                val link = WatchLink.read(Uri.parse(key)) ?: continue
                val rowId = rows.getLong(0)
                val uri =
                    if (preview) {
                        TvContractCompat.buildPreviewProgramUri(
                            rowId,
                        )
                    } else {
                        TvContractCompat.buildWatchNextProgramUri(rowId)
                    }
                if (server == null || server.storageId != link.serverId || (cards != null && key !in remaining)) {
                    resolver.delete(uri, null, null)
                } else if (cards != null) {
                    val (index, card) = remaining.getValue(key)
                    remaining.remove(key)
                    val position = rows.getLong(2)
                    val oldEngagement = if (preview) 0 else rows.getLong(rows.columnCount - 1)
                    val engagement =
                        if (position ==
                            card.title.offsetMs
                        ) {
                            maxOf(card.title.lastViewedAtMs ?: 0, oldEngagement)
                        } else {
                            System.currentTimeMillis()
                        }
                    val values = card.values(key, link, channel, index, engagement)
                    if (fields.drop(2).any { field ->
                            rows.getString(rows.getColumnIndexOrThrow(field)) !=
                                values.getAsString(field)
                        }
                    ) {
                        resolver.update(uri, values, null, null)
                    }
                }
            }
        } ?: return
        remaining.forEach { (key, indexed) ->
            val (index, card) = indexed
            val engagement = card.title.lastViewedAtMs ?: System.currentTimeMillis()
            resolver.insert(
                if (preview) PreviewPrograms.CONTENT_URI else table,
                card.values(key, checkNotNull(WatchLink.read(Uri.parse(key))), channel, index, engagement),
            )
        }
    }

    private fun Card.values(
        key: String,
        link: WatchLink,
        channel: Long?,
        index: Int,
        engagement: Long,
    ): ContentValues {
        val kind = title.kind as? TitleKind.Episode
        val intent = WatchLink.intentUri(context, link.serverId, link.titleId)

        // Both program tables share these columns in the platform contract.
        return ContentValues().apply {
            put(PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID, key)
            put(PreviewPrograms.COLUMN_CONTENT_ID, key)
            put(PreviewPrograms.COLUMN_INTENT_URI, intent.toString())
            put(
                PreviewPrograms.COLUMN_TYPE,
                if (kind ==
                    null
                ) {
                    PreviewPrograms.TYPE_MOVIE
                } else {
                    PreviewPrograms.TYPE_TV_EPISODE
                },
            )
            put(PreviewPrograms.COLUMN_TITLE, kind?.show?.takeIf { it.isNotBlank() } ?: title.name)
            put(PreviewPrograms.COLUMN_SHORT_DESCRIPTION, title.summary)
            put(PreviewPrograms.COLUMN_POSTER_ART_URI, poster?.toString())
            put(PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, PreviewPrograms.ASPECT_RATIO_2_3)
            put(PreviewPrograms.COLUMN_DURATION_MILLIS, title.durationMs)
            put(PreviewPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, title.offsetMs)
            put(PreviewPrograms.COLUMN_EPISODE_TITLE, if (kind != null) title.name else null)
            put(PreviewPrograms.COLUMN_SEASON_DISPLAY_NUMBER, kind?.season?.toString())
            put(PreviewPrograms.COLUMN_EPISODE_DISPLAY_NUMBER, kind?.episode?.toString())
            if (channel != null) {
                put(PreviewPrograms.COLUMN_CHANNEL_ID, channel)
                put(PreviewPrograms.COLUMN_WEIGHT, 12 - index)
            } else {
                put(WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE, WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                put(WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, engagement)
            }
        }
    }

    private fun safely(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Keep the last good list when Plex fails. Don't log titles, links or server URLs.
            Log.w("TvHome", "Could not sync launcher: ${e.javaClass.simpleName}")
        }
    }

    private data class Card(
        val title: Title,
        val poster: Uri?,
    )

    private companion object {
        const val CHANNEL_KEY = "continue-watching"
        val PROGRAM_FIELDS =
            arrayOf(
                BaseColumns._ID,
                PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID,
                PreviewPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS,
                PreviewPrograms.COLUMN_DURATION_MILLIS,
                PreviewPrograms.COLUMN_TITLE,
                PreviewPrograms.COLUMN_EPISODE_TITLE,
                PreviewPrograms.COLUMN_SHORT_DESCRIPTION,
                PreviewPrograms.COLUMN_POSTER_ART_URI,
                PreviewPrograms.COLUMN_SEASON_DISPLAY_NUMBER,
                PreviewPrograms.COLUMN_EPISODE_DISPLAY_NUMBER,
            )
    }
}
