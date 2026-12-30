package com.sammykins.player.jellyfin

import com.sammykins.player.model.Sidecar
import com.sammykins.player.model.SubtitleMatch
import com.sammykins.player.model.SubtitleSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.Locale

/** Whether this viewer may use the server's subtitle plugins. An administrator always may, whatever the flag says. */
fun Jellyfin.canFindSubtitles(): Boolean =
    policy().let { it.text("IsAdministrator") == "true" || it.text("EnableSubtitleManagement") == "true" }

/**
 * What the server's subtitle plugins have for [file], a media source. Choosing one plays it here and saves nothing.
 * Jellyfin saves a subtitle as the file's first track, which moves the numbers of the audio already playing.
 */
suspend fun Jellyfin.findSubtitles(
    file: String,
    language: String,
): List<SubtitleMatch> =
    withContext(Dispatchers.IO) {
        // The server asks each plugin in turn, over the internet.
        val calls = patient(30)
        list("Items/$file/RemoteSearch/Subtitles/${Locale.forLanguageTag(language).isO3Language}", calls)
            .mapNotNull { row ->
                val id = row.text("Id") ?: return@mapNotNull null
                val format =
                    Sidecar.Format.fromCodec(row.text("Format"))?.takeIf {
                        // An online result replaces text cues in place, outside the native sidecar renderer.
                        it == Sidecar.Format.Srt || it == Sidecar.Format.WebVtt
                    } ?: return@mapNotNull null
                val sdh = row.text("HearingImpaired") == "true"
                val forced = row.text("Forced") == "true"
                val track = Sidecar(id.hashCode().toLong(), format, language, row.text("Name"), forced, sdh)
                SubtitleMatch(track, row.text("ProviderName")) {
                    withContext(Dispatchers.IO) {
                        val file = url("Providers/Subtitles/Subtitles").newBuilder().addPathSegment(id).build()
                        val bytes =
                            calls.newCall(Request.Builder().url(file).build()).execute().use {
                                if (!it.isSuccessful) throw JellyfinError(it.code, false)
                                it.peekBody(SubtitleSource.MAX_BYTES + 1L).bytes()
                            }
                        SubtitleSource(track) { bytes }
                    }
                }
            }.distinctBy { it.track.id }
    }
