package com.sammykins.player.jellyfin

import com.sammykins.player.model.StreamProfile
import okhttp3.HttpUrl
import okhttp3.Request

/** A receiver gets only timing tags and local names. Even the title on an EXTINF line is untrusted. */
class CastConversion(
    private val playback: JellyfinPlayback,
    profile: StreamProfile,
) {
    val segments: Map<String, HttpUrl>
    val playlist: String

    init {
        val master = manifest(playback.url)
        val variant = requireNotNull(master.singleOrNull { it.startsWith("#EXT-X-STREAM-INF:") })
        val size = requireNotNull(RESOLUTION.find(variant)).groupValues
        require(profile.accepts(size[1].toInt(), size[2].toInt()))
        val path = requireNotNull(master.getOrNull(master.indexOf(variant) + 1))
        require(path.substringBefore('?') == "main.m3u8")
        val media = requireNotNull(playback.url.resolve(path))
        val files = mutableMapOf<String, HttpUrl>()
        val extension = if (profile.fragmentedMp4) "mp4" else "ts"
        var count = 0
        playlist =
            buildString {
                var pending = false
                for (line in manifest(media)) {
                    when {
                        line.isBlank() -> {
                            continue
                        }

                        pending -> {
                            val path = line.substringBefore('?')
                            require(SEGMENT.matches(path) && path.endsWith(".$extension"))
                            val name = "${count++}.$extension"
                            files[name] = requireNotNull(media.resolve(line))
                            appendLine(name)
                            pending = false
                        }

                        line.startsWith("#EXT-X-MAP:") -> {
                            require(profile.fragmentedMp4 && files.isEmpty())
                            val header = requireNotNull(MAP.matchEntire(line)).groupValues[1]
                            files["init.mp4"] = requireNotNull(media.resolve(header))
                            appendLine("#EXT-X-MAP:URI=\"init.mp4\"")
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
        require(count > 0 && ("init.mp4" in files) == profile.fragmentedMp4 && playlist.endsWith("#EXT-X-ENDLIST\n"))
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
private val MAP = Regex("#EXT-X-MAP:URI=\"(hls1/main/-1\\.mp4(?:\\?[^\"]*)?)\"")
private val SEGMENT = Regex("hls1/main/[0-9]{1,12}\\.(ts|mp4)")
private val TIMING = Regex("#EXT-X-(TARGETDURATION|MEDIA-SEQUENCE|VERSION):[0-9]+")
private val DURATION = Regex("#EXTINF:[0-9]+(?:\\.[0-9]+)?")
