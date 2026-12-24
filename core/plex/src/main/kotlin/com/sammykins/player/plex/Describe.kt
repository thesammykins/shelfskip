package com.sammykins.player.plex

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** A film or series Wikipedia has an article on, by its IMDb ID. */
internal data class Described(
    val imdbId: String,
    /** Null when Wikidata doesn't say which it is. */
    val show: Boolean?,
)

private const val CANDIDATES = 50

// CirrusSearch refuses a longer query.
private const val LONGEST_QUERY = 240
private const val FILMS_AND_SERIES = "hastemplate:\"Infobox film|Infobox television\""
private val word = Regex("[\\p{L}\\p{N}']+")
private val common =
    """
    a an the and or not of to in on at by for from with into out up over about after before while when where then than is
    are be been was were has have had do does can't doesn't isn't get gets who that which his her their its he she they it
    them him as but no only being one two film movie show series
    """.split(Regex("\\s+")).toSet()

// Never send account or server credentials to Wikipedia or Wikidata.
private val publicWeb by lazy {
    OkHttpClient
        .Builder()
        .callTimeout(7, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()
}

internal fun readPublic(url: HttpUrl): JsonObject =
    publicWeb
        .read(
            Request
                .Builder()
                .url(url)
                .header("User-Agent", "Shelfskip/1.0 (https://github.com/thesammykins/shelfskip)")
                .build(),
        ).jsonObject

internal fun wikidata(query: String): List<JsonObject> =
    readPublic(
        "https://query.wikidata.org/sparql"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("query", query)
            .addQueryParameter("format", "json")
            .build(),
    )["results"]?.jsonObject?.rows("bindings").orEmpty()

internal fun JsonObject.value(name: String): String? = get(name)?.jsonObject?.text("value")

/** The words that tell one story from another. Wikipedia matches any of them. */
internal fun descriptionQuery(description: String): String? {
    val words = word.findAll(description.lowercase()).map { it.value }.filter { it.length > 1 && it !in common }
    val kept = words.distinct().runningFold("") { all, next -> if (all.isEmpty()) next else "$all OR $next" }
    return kept.lastOrNull { it.length <= LONGEST_QUERY }?.ifEmpty { null }
}

/**
 * Films and series whose English Wikipedia article fits [description], likeliest first. A story many Wikipedias cover
 * beats a slightly closer match that few do.
 */
internal fun wikipediaTitles(description: String): List<Described> {
    val query = descriptionQuery(description) ?: return emptyList()
    val url =
        "https://en.wikipedia.org/w/api.php"
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("action", "query")
            .addQueryParameter("format", "json")
            .addQueryParameter("formatversion", "2")
            .addQueryParameter("generator", "search")
            .addQueryParameter("gsrsearch", "$query $FILMS_AND_SERIES")
            .addQueryParameter("gsrlimit", CANDIDATES.toString())
            .addQueryParameter("prop", "pageprops")
            .addQueryParameter("ppprop", "wikibase_item")
            .build()
    val items =
        readPublic(url)["query"]
            ?.jsonObject
            ?.rows("pages")
            .orEmpty()
            .sortedBy { it.text("index")?.toIntOrNull() }
            .mapNotNull { it["pageprops"]?.jsonObject?.text("wikibase_item") }
            .filter { it.matches(Regex("Q[0-9]+")) }
    if (items.isEmpty()) return emptyList()
    val known =
        wikidata(
            "SELECT ?item ?imdb ?film ?series ?links WHERE { VALUES ?item { ${items.joinToString(
                " ",
            ) { "wd:$it" }} } " +
                "?item wdt:P345 ?imdb ; wikibase:sitelinks ?links . " +
                "OPTIONAL { ?item wdt:P4947 ?film } OPTIONAL { ?item wdt:P4983 ?series } }",
        ).associateBy { it.value("item")?.substringAfterLast('/') }
    return items
        .mapIndexedNotNull { rank, item ->
            val row = known[item] ?: return@mapIndexedNotNull null
            // An IMDb ID can also name a person or a company.
            val imdb = row.value("imdb")?.takeIf(imdbId::matches) ?: return@mapIndexedNotNull null
            val film = row.value("film") != null
            val series = row.value("series") != null
            val likely = (row.value("links")?.toDoubleOrNull() ?: 0.0) / (rank + 20)
            likely to Described(imdb, series.takeIf { film != series })
        }.sortedByDescending { it.first }
        .map { it.second }
        .distinctBy { it.imdbId }
}
