package com.sammykins.player.model

import java.net.URLEncoder

/** Store a known destination, never a pasted URL (which may contain credentials). */
enum class SubtitleProvider(
    val label: String,
    val address: String,
    val browser: Boolean = false,
) {
    Plex("Plex", ""),
    Stremio("OpenSubtitles via Stremio", "https://opensubtitles-v3.strem.io/manifest.json"),
    SubtitleCat("Subtitle Cat", "https://www.subtitlecat.com", true),
    OpenSubtitles("OpenSubtitles.org", "https://www.opensubtitles.org", true),
    Addic7ed("Addic7ed", "https://www.addic7ed.com", true),
    ;

    /** A browser search uses only the public title and episode number, never the media filename. */
    fun browserSearch(title: Title): String? {
        val episode = title.kind as? TitleKind.Episode
        val name = (episode?.show ?: title.name).trim()
        if (name.isBlank() || name.any(Char::isISOControl) || path.containsMatchIn(name) ||
            name.contains("X-Plex-Token", ignoreCase = true)
        ) {
            return null
        }
        val query =
            buildString {
                // A title can hold a slash, such as Face/Off. Many sites refuse one in an address.
                append(name.replace('/', ' '))
                episode?.season?.let { append(" S${it.toString().padStart(2, '0')}") }
                episode?.episode?.let { append("E${it.toString().padStart(2, '0')}") }
            }
        val encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        return when (this) {
            SubtitleCat -> "$address/?search=$encoded"
            OpenSubtitles -> "$address/en/search2/moviename-$encoded"
            Addic7ed -> "$address/search.php?search=$encoded"
            else -> null
        }
    }

    companion object {
        /** A leading slash, a Windows or web path, or a slash before a file extension. */
        private val path = Regex("""^/|\\|://|/.*\.\w{2,4}$""")

        fun fromUrl(input: String): SubtitleProvider? {
            val url = input.trim().removeSuffix("/")
            if (url.isEmpty()) return if (input.isBlank()) Plex else null
            if (url == Stremio.address) return Stremio
            val host = url.lowercase().removePrefix("https://").removePrefix("www.")
            return when (host) {
                "opensubtitles-v3.strem.io" -> Stremio
                "subtitlecat.com" -> SubtitleCat
                "opensubtitles.org" -> OpenSubtitles
                "addic7ed.com" -> Addic7ed
                else -> null
            }
        }
    }
}
