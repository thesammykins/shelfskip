package com.sammykins.player.jellyfin

import com.sammykins.player.model.StreamLimit
import okhttp3.HttpUrl
import okhttp3.Request

/** A receiver gets only timing tags and local names. Even the title on an EXTINF line is untrusted. */
class CastConversion(
    private val playback: JellyfinPlayback,
    limit: StreamLimit,
) {
    val segments: Map<String, HttpUrl>
    val playlist: String

    init {
        val master = manifest(playback.url)
        val variant = requireNotNull(master.singleOrNull { it.startsWith("#EXT-X-STREAM-INF:") })
        val size = requireNotNull(RESOLUTION.find(variant)).groupValues
        require(size[1].toInt() in 1..limit.width && size[2].toInt() in 1..limit.height)
        val path = requireNotNull(master.getOrNull(master.indexOf(variant) + 1))
        require(path.substringBefore('?') == "main.m3u8")
        val media = requireNotNull(playback.url.resolve(path))
        val files = mutableMapOf<String, HttpUrl>()
        playlist =
            buildString {
                var pending = false
                for (line in manifest(media)) {
                    when {
                        line.isBlank() -> {
                            continue
                        }

                        pending -> {
                            require(SEGMENT.matches(line.substringBefore('?')))
                            val name = "${files.size}.ts"
                            files[name] = requireNotNull(media.resolve(line))
                            appendLine(name)
                            pending = false
                        }

                        DURATION.matches(line.substringBefore(',')) -> {
                            appendLine("${line.substringBefore(',')},")
                            pending = true
                        }

                        line == "#EXTM3U" || line == "#EXT-X-ENDLIST" || line == "#EXT-X-PLAYLIST-TYPE:VOD" ||
                            TIMING.matches(line) -> {
                            appendLine(line)
                        }

                        else -> {
                            throw IllegalArgumentException("Unsupported Jellyfin playlist")
                        }
                    }
                }
            }
        require(files.isNotEmpty() && playlist.endsWith("#EXT-X-ENDLIST\n"))
        segments = files
    }

    private fun manifest(url: HttpUrl): List<String> =
        playback.calls.newCall(Request.Builder().url(url).build()).execute().use {
            require(it.isSuccessful && !it.body.source().request(8_388_609))
            it.body
                .string()
                .lines()
                .also { lines -> require(lines.first() == "#EXTM3U") }
        }
}

private val RESOLUTION = Regex("(?:[:,])RESOLUTION=([0-9]{1,5})x([0-9]{1,5})(?:,|$)")
private val SEGMENT = Regex("hls1/main/[0-9]{1,12}\\.ts")
private val TIMING = Regex("#EXT-X-(TARGETDURATION|MEDIA-SEQUENCE|VERSION):[0-9]+")
private val DURATION = Regex("#EXTINF:[0-9]+(?:\\.[0-9]+)?")
