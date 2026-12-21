// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import de.darksoon.radiowave.core.podcast.feed.RssParser
import de.darksoon.radiowave.core.podcast.net.SafeHeadFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File

/** Title and cover of a podroll recommendation, read from the beginning of its feed. */
@Serializable
data class PodrollPreview(
    val feedUrl: String,
    val title: String,
    val author: String? = null,
    /** https only. */
    val artworkUrl: String? = null,
)

/**
 * Cache entry. [failures] counts attempts since the last success; it is raised *before* each
 * attempt, so a feed that crashes the parser is not retried at once after a restart.
 */
@Serializable
internal data class CachedPreview(
    val attemptAtMs: Long,
    val preview: PodrollPreview? = null,
    val failures: Int = 0,
)

/** Loads the first bytes of a feed (see [SafeHeadFetcher]); a seam for tests. */
fun interface FeedHeadSource {
    suspend fun fetch(url: String): ByteArray?
}

/**
 * A podroll entry is only a feed URL. To show it, the first [MAX_BYTES] of that feed are
 * loaded straight from its publisher — https and public addresses only — and only the channel
 * header is parsed. Successes are kept a week; failures are retried with growing pauses.
 * At most [PARALLEL] feeds load at once; results reach the caller one by one.
 */
class PodrollPreviewLoader internal constructor(
    private val source: FeedHeadSource,
    private val store: JsonFileStore<Map<String, CachedPreview>>,
    private val clock: () -> Long,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(client: OkHttpClient, file: File, json: Json) : this(
        source = SafeHeadFetcher(client).let { fetcher ->
            FeedHeadSource { url -> fetcher.fetch(url, MAX_BYTES, ACCEPT) }
        },
        store = JsonFileStore(file, MapSerializer(String.serializer(), CachedPreview.serializer()), json),
        clock = System::currentTimeMillis,
    )

    private val parser = RssParser()
    private val mutex = Mutex()
    private var cache: MutableMap<String, CachedPreview>? = null

    /**
     * Previews for [feedUrls] in their order, emitted again whenever one more is known. With
     * [allowNetwork] false (metered connection, suggestions off) only cached entries are used.
     */
    fun previews(feedUrls: List<String>, allowNetwork: Boolean): Flow<List<PodrollPreview>> = channelFlow {
        val known = HashMap<String, PodrollPreview>()
        fun snapshot() = feedUrls.mapNotNull { known[it] }

        val due = mutex.withLock {
            val entries = entriesLocked()
            val now = clock()
            feedUrls.filter { url ->
                val entry = entries[url]
                entry?.preview?.let { known[url] = it }
                entry == null || isDue(entry, now)
            }
        }
        send(snapshot())
        if (!allowNetwork || due.isEmpty()) return@channelFlow

        val gate = Semaphore(PARALLEL)
        due.forEach { url ->
            launch {
                gate.withPermit {
                    val loaded = attempt(url)
                    if (loaded != null) {
                        synchronized(known) { known[url] = loaded }
                        send(synchronized(known) { snapshot() })
                    }
                }
            }
        }
    }

    /** One guarded attempt: the failure is recorded first and replaced on success. */
    private suspend fun attempt(url: String): PodrollPreview? {
        update(url) { old -> CachedPreview(clock(), old?.preview, (old?.failures ?: 0) + 1) }
        val preview = try {
            val bytes = source.fetch(url) ?: return null
            withContext(io) { parser.parseHeader(bytes, baseUrl = url) }.let { header ->
                PodrollPreview(
                    feedUrl = url,
                    title = header.title,
                    author = header.author,
                    artworkUrl = header.artworkUrl?.takeIf { it.startsWith("https://", ignoreCase = true) },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Hostile or broken feeds (also StackOverflowError and the like) only cost this entry.
            return null
        }
        update(url) { CachedPreview(clock(), preview, 0) }
        return preview
    }

    private suspend fun update(url: String, change: (CachedPreview?) -> CachedPreview) {
        val snapshot = mutex.withLock {
            val entries = entriesLocked()
            entries[url] = change(entries[url])
            val now = clock()
            entries.entries.removeAll { now - it.value.attemptAtMs > FORGET_MS }
            entries.toMap()
        }
        withContext(io) { store.write(snapshot) }
    }

    private suspend fun entriesLocked(): MutableMap<String, CachedPreview> =
        cache ?: withContext(io) { store.read() }.orEmpty().toMutableMap().also { cache = it }

    companion object {
        /** The channel header sits at the top of a feed; this is plenty for it. */
        const val MAX_BYTES = 256L * 1024
        const val PARALLEL = 4
        private const val ACCEPT = "application/rss+xml, application/xml;q=0.9, text/xml;q=0.8, */*;q=0.5"
        internal const val TTL_MS = 7L * 24 * 60 * 60 * 1000
        internal const val FAILURE_BASE_MS = 24L * 60 * 60 * 1000
        private const val FAILURE_MAX_MS = 14L * 24 * 60 * 60 * 1000
        private const val FORGET_MS = 60L * 24 * 60 * 60 * 1000

        /** Success: after a week. Failure n: after 1, 2, 4 … days, at most two weeks. */
        internal fun isDue(entry: CachedPreview, now: Long): Boolean {
            val age = now - entry.attemptAtMs
            if (age < 0) return true
            if (entry.failures == 0) return age >= TTL_MS
            val pause = (FAILURE_BASE_MS shl (entry.failures - 1).coerceIn(0, 4)).coerceAtMost(FAILURE_MAX_MS)
            return age >= pause
        }
    }
}
