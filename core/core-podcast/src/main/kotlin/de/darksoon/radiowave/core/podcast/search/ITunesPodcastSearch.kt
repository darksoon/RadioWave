// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.search

import de.darksoon.radiowave.core.podcast.discover.PodcastGenre
import de.darksoon.radiowave.core.podcast.feed.RssParser
import de.darksoon.radiowave.core.podcast.model.PodcastSearchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** Podcast directory search. An interface so view models can be tested with a fake. */
interface PodcastSearch {
    suspend fun search(term: String): List<PodcastSearchResult>
}

/**
 * Apple's public iTunes Search API (no key, no account). Only the search term, the device's
 * store country and the IP address reach Apple; subscribing afterwards loads the RSS feed
 * directly from the publisher, not through Apple.
 */
class ITunesPodcastSearch(
    private val client: OkHttpClient,
    private val json: Json,
    private val baseUrl: HttpUrl = "https://itunes.apple.com/".toHttpUrl(),
    /** Storefront (see StoreCountry); null sends none and Apple uses the US store. */
    private val countryProvider: () -> String? = { null },
) : PodcastSearch {

    override suspend fun search(term: String): List<PodcastSearchResult> = withContext(Dispatchers.IO) {
        val query = term.trim()
        if (query.isEmpty()) return@withContext emptyList()
        val url = baseUrl.newBuilder()
            .addPathSegment("search")
            .addQueryParameter("media", "podcast")
            .addQueryParameter("entity", "podcast")
            .addQueryParameter("term", query)
            .addQueryParameter("limit", "50")
            .apply {
                countryProvider()?.let { addQueryParameter("country", it) }
            }
            .build()
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("iTunes search failed: HTTP ${response.code}")
            parse(response.body.string())
        }
    }

    internal fun parse(body: String): List<PodcastSearchResult> = parseITunesPodcasts(json, body)
}

/** Search and lookup answers of the iTunes API share one shape; hits without a usable feed are dropped. */
internal fun parseITunesPodcasts(json: Json, body: String): List<PodcastSearchResult> {
    val dto = json.decodeFromString(ITunesPodcastResponse.serializer(), body)
    return dto.results.mapNotNull { result ->
        val feedUrl = RssParser.resolveUrl(result.feedUrl, null) ?: return@mapNotNull null
        val title = result.collectionName?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        PodcastSearchResult(
            collectionId = result.collectionId ?: 0L,
            title = title,
            author = result.artistName,
            feedUrl = feedUrl,
            artworkUrl = RssParser.resolveUrl(result.artworkUrl600 ?: result.artworkUrl100, null),
            genre = result.primaryGenreName,
            // genreIds mixes subgenres, "Podcasts" (26) and the top-level genre.
            appleGenreId = result.genreIds.firstNotNullOfOrNull { PodcastGenre.fromAppleId(it.toIntOrNull()) }?.appleId,
        )
    }.distinctBy { it.feedUrl }
}

@Serializable
internal data class ITunesPodcastResponse(
    val resultCount: Int = 0,
    val results: List<ITunesPodcastResult> = emptyList(),
)

@Serializable
internal data class ITunesPodcastResult(
    val collectionId: Long? = null,
    val collectionName: String? = null,
    val artistName: String? = null,
    val feedUrl: String? = null,
    val artworkUrl100: String? = null,
    val artworkUrl600: String? = null,
    val primaryGenreName: String? = null,
    val genreIds: List<String> = emptyList(),
)
