// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.chapters

import de.darksoon.radiowave.core.podcast.model.Chapter
import de.darksoon.radiowave.core.podcast.model.Episode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Chapters of an episode for the player: the feed's Podlove chapters when present, otherwise
 * the Podcasting 2.0 chapters file. That file is fetched only here — when the listener opens
 * the episode — only over https (redirects included) and only up to [maxBytes]. Successful
 * results are kept in memory for the session; failures are not, so a later open retries.
 */
class ChaptersLoader(
    client: OkHttpClient,
    private val maxBytes: Long = MAX_BYTES,
    /** https only; tests swap this to reach a plain-http mock server. */
    private val isAllowedUrl: (String) -> Boolean = ::isHttps,
) {
    private val client = client.newBuilder().callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
    private val cache = object : LinkedHashMap<String, List<Chapter>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Chapter>>?): Boolean = size > CACHE_SIZE
    }

    suspend fun chaptersFor(episode: Episode): List<Chapter> {
        if (episode.chapters.isNotEmpty()) return ChapterParser.withinDuration(episode.chapters, episode.durationMs)
        val url = episode.chaptersUrl?.takeIf(isAllowedUrl) ?: return emptyList()
        synchronized(cache) { cache[url] }?.let { return ChapterParser.withinDuration(it, episode.durationMs) }
        val chapters = fetch(url) ?: return emptyList()
        synchronized(cache) { cache[url] = chapters }
        return ChapterParser.withinDuration(chapters, episode.durationMs)
    }

    private suspend fun fetch(url: String): List<Chapter>? = withContext(Dispatchers.IO) {
        val request = try {
            Request.Builder()
                .url(url)
                .header("Accept", "application/json+chapters, application/json;q=0.9, */*;q=0.1")
                .build()
        } catch (e: IllegalArgumentException) {
            return@withContext null
        }
        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                // A redirect must not leave https.
                if (!isAllowedUrl(response.request.url.toString())) return@use null
                val bytes = readLimited(response.body) ?: return@use null
                ChapterParser.parseJson(bytes, baseUrl = response.request.url.toString())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            null
        }
    }

    /** The body, or null when it is larger than [maxBytes]. */
    private fun readLimited(body: ResponseBody): ByteArray? {
        if (body.contentLength() > maxBytes) return null
        val out = ByteArrayOutputStream()
        body.byteStream().use { input ->
            val buffer = ByteArray(8 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) return null
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }

    companion object {
        const val MAX_BYTES = 512L * 1024
        private const val CALL_TIMEOUT_SECONDS = 20L
        private const val CACHE_SIZE = 32

        internal fun isHttps(url: String): Boolean = url.trim().startsWith("https://", ignoreCase = true)
    }
}
