// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import de.darksoon.radiowave.core.podcast.feed.FeedParseException
import de.darksoon.radiowave.core.podcast.feed.RssParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Title and cover of a podroll recommendation, read from the beginning of its feed. */
@Serializable
data class PodrollPreview(
    val feedUrl: String,
    val title: String,
    val author: String? = null,
    val artworkUrl: String? = null,
)

@Serializable
internal data class CachedPreview(val loadedAtMs: Long, val preview: PodrollPreview? = null)

/**
 * A podroll entry is only a feed URL. To show it, the first [MAX_BYTES] of that feed are
 * loaded straight from its publisher (like following it would) and only the channel header is
 * parsed. Results — also failures — are cached, so a feed is asked at most once a week.
 */
class PodrollPreviewLoader(client: OkHttpClient, file: File, json: Json) {

    private val store = JsonFileStore(file, MapSerializer(String.serializer(), CachedPreview.serializer()), json)
    private val parser = RssParser()
    private var clock: () -> Long = System::currentTimeMillis

    internal fun clockForTest(clock: () -> Long) {
        this.clock = clock
    }

    private val client = client.newBuilder().callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
    private val mutex = Mutex()
    private var cache: MutableMap<String, CachedPreview>? = null

    /** Previews for [feedUrls] in the given order; unreachable or invalid feeds are left out. */
    suspend fun load(feedUrls: List<String>): List<PodrollPreview> = mutex.withLock {
        val entries = cache ?: withContext(Dispatchers.IO) { store.read() }.orEmpty().toMutableMap().also { cache = it }
        val now = clock()
        var changed = false
        val result = feedUrls.mapNotNull { url ->
            val cached = entries[url]
            val ttl = if (cached?.preview != null) TTL_MS else FAILURE_TTL_MS
            if (cached != null && now - cached.loadedAtMs in 0 until ttl) return@mapNotNull cached.preview
            val loaded = fetch(url)
            // A network error with an older answer at hand: keep showing the older answer.
            if (loaded == null && cached?.preview != null) return@mapNotNull cached.preview
            entries[url] = CachedPreview(loadedAtMs = now, preview = loaded)
            changed = true
            loaded
        }
        if (changed) {
            // Forget entries nobody asked about for a long time.
            entries.entries.removeAll { now - it.value.loadedAtMs > FORGET_MS }
            val snapshot = entries.toMap()
            withContext(Dispatchers.IO) { store.write(snapshot) }
        }
        result
    }

    private suspend fun fetch(url: String): PodrollPreview? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/rss+xml, application/xml;q=0.9, text/xml;q=0.8, */*;q=0.5")
                .build()
            val bytes = client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val source = response.body.source()
                source.request(MAX_BYTES)
                source.buffer.readByteArray(minOf(source.buffer.size, MAX_BYTES))
            }
            val header = parser.parseHeader(bytes, baseUrl = url)
            PodrollPreview(feedUrl = url, title = header.title, author = header.author, artworkUrl = header.artworkUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            null
        } catch (e: FeedParseException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    companion object {
        /** The channel header sits at the top of a feed; this is plenty for it. */
        const val MAX_BYTES = 256L * 1024
        private const val CALL_TIMEOUT_SECONDS = 20L
        private const val TTL_MS = 7L * 24 * 60 * 60 * 1000
        private const val FAILURE_TTL_MS = 24L * 60 * 60 * 1000
        private const val FORGET_MS = 60L * 24 * 60 * 60 * 1000
    }
}
