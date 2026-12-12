package com.sammykins.player.plex

import com.sammykins.player.model.ReviewPage
import com.sammykins.player.model.TitleRating
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

private val imdbId = Regex("tt[0-9]{7,10}")
private val tmdbId = Regex("[1-9][0-9]{0,9}")

internal fun JsonObject.ratings(): List<TitleRating> {
    val kind = text("type")
    val ids = listOfNotNull(text("guid")) + rows("Guid").mapNotNull { it.text("id") }

    fun id(
        provider: String,
        pattern: Regex,
    ) = ids
        .filter { it.startsWith("$provider://") }
        .map { it.substringAfter("://") }
        .filter(pattern::matches)
        .distinct()
        .singleOrNull()
    val imdb = id("imdb", imdbId)
    // A TMDB episode ID is not its series ID. Never open an unrelated series with that number.
    val path =
        when (kind) {
            "movie" -> "movie"
            "show" -> "tv"
            else -> null
        }

    fun rating(
        image: String?,
        type: String?,
        raw: String?,
    ): TitleRating? {
        val value = raw?.toDoubleOrNull()?.takeIf { it in 0.0..10.0 } ?: return null
        val source = image?.substringBefore("://")?.lowercase() ?: type ?: "Rating"
        val audience = type == "audience" || image?.substringAfterLast('.') in listOf("upright", "spilled")
        val page =
            when (source) {
                "imdb" -> {
                    imdb?.let { ReviewPage.Direct("https://www.imdb.com/title/$it/reviews/") }
                }

                "tmdb", "themoviedb" -> {
                    if (path == null) {
                        null
                    } else {
                        id("tmdb", tmdbId)?.let {
                            ReviewPage.Direct("https://www.themoviedb.org/$path/$it/reviews")
                        }
                    }
                }

                "rottentomatoes" -> {
                    if (path == null) null else imdb?.let { ReviewPage.RottenTomatoes(it, kind == "show") }
                }

                else -> {
                    null
                }
            }
        return TitleRating(source, value, audience, page)
    }
    return rows("Rating").mapNotNull { rating(it.text("image"), it.text("type"), it.text("value")) }.ifEmpty {
        listOfNotNull(
            rating(text("ratingImage"), "critic", text("rating")),
            rating(text("audienceRatingImage"), "audience", text("audienceRating")),
        )
    }
}

// Never send server credentials to Wikidata. Only a click on Rotten Tomatoes needs this client.
private val reviewsClient by lazy {
    OkHttpClient
        .Builder()
        .callTimeout(7, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
}

/** Resolve an exact IMDb ID to a Rotten Tomatoes path, never a guessed slug from the title. */
fun TitleRating.reviewUrl(): String? {
    val page = reviews ?: return null
    if (page is ReviewPage.Direct) return page.url
    require(page is ReviewPage.RottenTomatoes)
    if (!imdbId.matches(page.imdbId)) return null
    val query = "SELECT ?id WHERE { ?item wdt:P345 \"${page.imdbId}\" ; wdt:P1258 ?id . } LIMIT 2"
    val url =
        "https://query.wikidata.org/sparql"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("query", query)
            .addQueryParameter("format", "json")
            .build()
    val request =
        Request
            .Builder()
            .url(url)
            .header("User-Agent", "Shelfskip/1.0 (https://github.com/thesammykins/shelfskip)")
            .build()
    val slug =
        try {
            reviewsClient
                .read(request)
                .jsonObject["results"]
                ?.jsonObject
                ?.rows("bindings")
                ?.singleOrNull()
                ?.get("id")
                ?.jsonObject
                ?.text("value")
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } ?: return null
    val prefix = if (page.show) "tv" else "m"
    if (!Regex("$prefix/[a-zA-Z0-9_-]+").matches(slug)) return null
    // Series aggregate reviews on the show page; only films and individual seasons have /reviews.
    val suffix =
        when {
            page.show -> ""
            audience -> "/reviews/all-audience"
            else -> "/reviews/all-critics"
        }
    return "https://www.rottentomatoes.com/$slug$suffix"
}
