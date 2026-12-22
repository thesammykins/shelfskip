@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.sammykins.player.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.sammykins.player.model.Sidecar
import com.sammykins.player.model.SubtitleSource

internal const val SIDECAR_PREFIX = "sidecar:"

private val Sidecar.uri get() = Uri.parse("$SIDECAR_PREFIX$id")

private val Sidecar.mime get() =
    when (format) {
        Sidecar.Format.Ass, Sidecar.Format.Ssa -> MimeTypes.TEXT_SSA
        Sidecar.Format.Srt -> MimeTypes.APPLICATION_SUBRIP
        Sidecar.Format.WebVtt, Sidecar.Format.Smi -> MimeTypes.TEXT_VTT
    }

internal fun Sidecar.configuration(): MediaItem.SubtitleConfiguration =
    MediaItem.SubtitleConfiguration
        .Builder(uri)
        .setId(uri.toString())
        .setMimeType(mime)
        .setLabel(label)
        .setLanguage(language)
        .setSelectionFlags(if (forced) C.SELECTION_FLAG_FORCED else 0)
        .setRoleFlags(if (sdh) C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND else C.ROLE_FLAG_SUBTITLE)
        .build()

/** A missing child source would fail Media3's merged timeline. Supply an empty text document instead. */
internal fun DataSource.Factory.withSidecars(subtitles: List<SubtitleSource>): DataSource.Factory {
    if (subtitles.isEmpty()) return this
    val byUri = subtitles.associateBy { it.track.uri }
    return DataSource.Factory {
        val video = createDataSource()
        object : DataSource by video {
            private var current = video

            override fun open(dataSpec: DataSpec): Long {
                val subtitle = byUri[dataSpec.uri]
                current =
                    if (subtitle == null) {
                        video
                    } else {
                        val empty =
                            when (subtitle.track.mime) {
                                MimeTypes.TEXT_SSA -> "[Script Info]\nScriptType: v4.00+\n[Events]\n"
                                MimeTypes.TEXT_VTT -> "WEBVTT\n\n"
                                else -> "\n"
                            }
                        ByteArrayDataSource(subtitle.read() ?: empty.toByteArray())
                    }
                return current.open(dataSpec)
            }

            override fun getUri() = current.uri

            override fun read(
                buffer: ByteArray,
                offset: Int,
                length: Int,
            ) = current.read(buffer, offset, length)

            override fun close() = current.close()
        }
    }
}
