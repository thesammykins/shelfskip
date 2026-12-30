package com.sammykins.player.plex

import com.sammykins.player.model.Sidecar
import com.sammykins.player.model.SubtitleMatch
import com.sammykins.player.model.SubtitleSource
import com.sammykins.player.model.TitleKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** The official OpenSubtitles v3 add-on. No Plex interceptors, cookies, filenames or redirects. */
internal object StremioSubtitles {
    private val client =
        OkHttpClient
            .Builder()
            .followRedirects(false)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    private val file = Regex("https://subs[0-9]*\\.strem\\.io/en/download/subencoding-stremio-utf8/src-api/file/[0-9]+")

    fun search(
        imdb: String,
        kind: TitleKind,
        language: String,
    ): List<SubtitleMatch> {
        require(imdb.matches(Regex("tt[0-9]{7,10}")))
        val episode = kind as? TitleKind.Episode
        val path =
            when {
                kind is TitleKind.Movie -> {
                    "movie/$imdb"
                }

                episode?.season != null && episode.episode != null -> {
                    "series/$imdb:${episode.season}:${episode.episode}"
                }

                else -> {
                    return emptyList()
                }
            }
        val code = Locale.forLanguageTag(language).isO3Language
        val data = read("https://opensubtitles-v3.strem.io/subtitles/$path.json")
        val results = json.parseToJsonElement(data.decodeToString()).jsonObject
        if ("subtitles" !in results) throw IOException("Invalid subtitle results")
        return results
            .rows("subtitles")
            .mapNotNull { row ->
                if (row.text("lang") !in listOf(language, code)) return@mapNotNull null
                if (episode != null && (
                        row.text("season")?.toIntOrNull() != episode.season ||
                            row.text("episode")?.toIntOrNull() != episode.episode
                    )
                ) {
                    return@mapNotNull null
                }
                val url = row.text("url")?.takeIf(file::matches) ?: return@mapNotNull null
                val id = row.text("id")?.toLongOrNull() ?: return@mapNotNull null
                val label = row.text("subtitleFileName") ?: return@mapNotNull null
                val format =
                    when (label.substringAfterLast('.').lowercase()) {
                        "srt" -> Sidecar.Format.Srt
                        "vtt" -> Sidecar.Format.WebVtt
                        else -> return@mapNotNull null
                    }
                val track = Sidecar(id, format, language, label, forced = false, sdh = false)
                SubtitleMatch(track, "OpenSubtitles via Stremio") {
                    withContext(Dispatchers.IO) {
                        val bytes = read(url)
                        SubtitleSource(track) { bytes }
                    }
                }
            }.distinctBy { it.track.id }
    }

    private fun read(url: String): ByteArray =
        client.newCall(Request.Builder().url(url).build()).execute().use {
            if (it.code != 200) throw IOException("Subtitle service unavailable")
            val source = it.body.source()
            if (source.request(SubtitleSource.MAX_BYTES + 1L)) throw IOException("Subtitle response too large")
            source.readByteArray()
        }
}
