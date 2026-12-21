// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import de.darksoon.radiowave.core.podcast.feed.RssParser
import de.darksoon.radiowave.core.podcast.feed.TextSanitizer
import de.darksoon.radiowave.core.podcast.model.PodcastSearchResult
import de.darksoon.radiowave.core.podcast.search.parseITunesPodcasts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale

/**
 * One entry of a chart. Charts carry no feed URL: it is looked up (by [collectionId]) only
 * when the listener opens or follows the show.
 */
@Serializable
data class ChartPodcast(
    val collectionId: Long,
    val title: String,
    val author: String? = null,
    val artworkUrl: String? = null,
    /** Top-level Apple genre id, when known (see [PodcastGenre]). */
    val genreId: Int? = null,
)

/** Thrown when Apple answers with an error status (the storefront may not exist). */
class ChartHttpException(val code: Int) : IOException("Apple charts: HTTP $code")

/** Top lists of Apple's podcast directory plus the id lookup. An interface for tests. */
interface PodcastCharts {
    /** Top podcasts of [country] (ISO code), overall or of one [genre]. */
    suspend fun top(country: String, genre: PodcastGenre?): List<ChartPodcast>

    /** Resolves a chart entry to its feed (iTunes lookup); null when Apple has no usable feed. */
    suspend fun lookup(collectionId: Long, country: String): PodcastSearchResult?
}

/**
 * Apple's public chart feeds — no key, no account. Only the country, the genre id (for a
 * category) and the IP address reach Apple; nothing about the listener's subscriptions.
 *
 * Overall charts come from the marketing-tools RSS generator (v2); it ignores genres, so
 * category charts use the older iTunes RSS feed, which is also the fallback for the overall list.
 */
class AppleChartsClient(
    private val client: OkHttpClient,
    private val json: Json,
    private val marketingBaseUrl: HttpUrl = "https://rss.marketingtools.apple.com/".toHttpUrl(),
    private val itunesBaseUrl: HttpUrl = "https://itunes.apple.com/".toHttpUrl(),
) : PodcastCharts {

    override suspend fun top(country: String, genre: PodcastGenre?): List<ChartPodcast> = withContext(Dispatchers.IO) {
        val cc = country.lowercase(Locale.ROOT)
        if (genre == null) {
            try {
                return@withContext AppleChartsParser.parse(json, get(marketingUrl(cc)), requestedGenre = null)
                    .ifEmpty { throw IOException("Empty chart") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Fall through to the classic feed below.
            }
        }
        AppleChartsParser.parse(json, get(legacyUrl(cc, genre)), requestedGenre = genre)
    }

    override suspend fun lookup(collectionId: Long, country: String): PodcastSearchResult? = withContext(Dispatchers.IO) {
        val url = itunesBaseUrl.newBuilder()
            .addPathSegment("lookup")
            .addQueryParameter("id", collectionId.toString())
            .addQueryParameter("entity", "podcast")
            .addQueryParameter("country", country.lowercase(Locale.ROOT))
            .build()
        parseITunesPodcasts(json, get(url)).firstOrNull()
    }

    internal fun marketingUrl(cc: String): HttpUrl = marketingBaseUrl.newBuilder()
        .addPathSegments("api/v2/$cc/podcasts/top/$LIMIT/podcasts.json")
        .build()

    internal fun legacyUrl(cc: String, genre: PodcastGenre?): HttpUrl = itunesBaseUrl.newBuilder()
        .addPathSegment(cc)
        .addPathSegments("rss/toppodcasts/limit=$LIMIT")
        .apply { if (genre != null) addPathSegment("genre=${genre.appleId}") }
        .addPathSegment("json")
        .build()

    private fun get(url: HttpUrl): String {
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw ChartHttpException(response.code)
            val source = response.body.source()
            // request() is true when more than the limit is available.
            if (source.request(MAX_BYTES + 1)) throw IOException("Chart too large")
            return source.buffer.readUtf8()
        }
    }

    companion object {
        const val LIMIT = 50
        private const val MAX_BYTES = 2L * 1024 * 1024
    }
}

/** Parses both chart formats Apple serves (marketing-tools v2 and the classic iTunes RSS JSON). */
object AppleChartsParser {

    private val SIZE_SUFFIX = Regex("""/\d+x\d+(bb|cc|sr)?(\.[A-Za-z]+)$""")

    /**
     * [requestedGenre] is attached to every entry of a category chart: the classic feed names
     * only the subgenre, in the storefront's language.
     */
    fun parse(json: Json, body: String, requestedGenre: PodcastGenre?): List<ChartPodcast> {
        val root = json.parseToJsonElement(body) as? JsonObject ?: return emptyList()
        val feed = root["feed"] as? JsonObject ?: return emptyList()
        val items = when {
            feed["results"] is JsonArray -> (feed["results"] as JsonArray).mapNotNull { parseMarketing(it) }
            feed.containsKey("entry") -> asList(feed["entry"]).mapNotNull { parseLegacy(it) }
            else -> emptyList()
        }
        return items
            .map { if (requestedGenre != null) it.copy(genreId = requestedGenre.appleId) else it }
            .distinctBy { it.collectionId }
    }

    private fun parseMarketing(element: JsonElement): ChartPodcast? {
        val obj = element as? JsonObject ?: return null
        val kind = obj.string("kind")
        if (kind != null && kind != "podcasts" && kind != "podcast") return null
        val id = obj.string("id")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val title = TextSanitizer.singleLine(obj.string("name"), maxLength = 200) ?: return null
        val genreId = asList(obj["genres"]).firstNotNullOfOrNull { genre ->
            PodcastGenre.fromAppleId((genre as? JsonObject)?.string("genreId")?.toIntOrNull())
        }?.appleId
        return ChartPodcast(
            collectionId = id,
            title = title,
            author = TextSanitizer.singleLine(obj.string("artistName"), maxLength = 200),
            artworkUrl = largerArtwork(obj.string("artworkUrl100")),
            genreId = genreId,
        )
    }

    private fun parseLegacy(element: JsonElement): ChartPodcast? {
        val obj = element as? JsonObject ?: return null
        val id = ((obj["id"] as? JsonObject)?.get("attributes") as? JsonObject)?.string("im:id")
            ?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val title = TextSanitizer.singleLine(obj.label("im:name"), maxLength = 200) ?: return null
        // Largest of the offered sizes (55/60/170), then asked for in a sharper size.
        val image = asList(obj["im:image"]).mapNotNull { it as? JsonObject }
            .maxByOrNull { (it["attributes"] as? JsonObject)?.string("height")?.toIntOrNull() ?: 0 }
            ?.string("label")
        val categoryId = ((obj["category"] as? JsonObject)?.get("attributes") as? JsonObject)?.string("im:id")?.toIntOrNull()
        return ChartPodcast(
            collectionId = id,
            title = title,
            author = TextSanitizer.singleLine(obj.label("im:artist"), maxLength = 200),
            artworkUrl = largerArtwork(image),
            genreId = PodcastGenre.fromAppleId(categoryId)?.appleId,
        )
    }

    /** Apple's image URLs end in the size (`…/100x100bb.png`); 400 px suits the cards. */
    internal fun largerArtwork(url: String?): String? {
        val safe = RssParser.resolveUrl(url, null) ?: return null
        return SIZE_SUFFIX.replace(safe) { match -> "/400x400bb${match.groupValues[2]}" }
    }

    /** The classic feed turns a one-element list into a bare object. */
    private fun asList(element: JsonElement?): List<JsonElement> = when (element) {
        is JsonArray -> element
        is JsonObject -> listOf(element)
        else -> emptyList()
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.label(key: String): String? = (this[key] as? JsonObject)?.string("label")
}
