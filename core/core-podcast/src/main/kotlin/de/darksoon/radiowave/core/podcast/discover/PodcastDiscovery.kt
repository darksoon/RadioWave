// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import de.darksoon.radiowave.core.podcast.net.StoreCountry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * A chart as shown. [country] is the storefront it really comes from (`us` after a fallback);
 * [isStale] when loading failed and an older copy is shown instead.
 */
data class ChartResult(
    val items: List<ChartPodcast>,
    val fetchedAtMs: Long,
    val country: String,
    val isStale: Boolean = false,
)

/**
 * Charts with a local cache: a chart younger than [TTL_MS] is served from the device; an
 * older one is re-loaded and, if that fails, shown anyway with [ChartResult.isStale]. An empty
 * answer counts as a failure (never cached). Metadata requests like these do not fall under
 * the Wi-Fi-only download rule — the same as the podcast search.
 */
class PodcastDiscovery internal constructor(
    private val charts: PodcastCharts,
    private val cache: ChartsCache,
    private val countryProvider: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(charts: PodcastCharts, cacheDir: File, json: Json, countryProvider: () -> String) :
        this(charts, ChartsCache(cacheDir, json), countryProvider)

    // One lock per chart: loading News does not wait for Comedy.
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** Storefront asked for charts and lookups. */
    val country: String get() = countryProvider()

    /** Throws [IOException] only when loading failed and nothing is cached. */
    suspend fun chart(genre: PodcastGenre?, forceRefresh: Boolean = false): ChartResult {
        val cc = country
        val lock = locks.getOrPut("$cc-${genre?.appleId}") { Mutex() }
        return lock.withLock { chartLocked(cc, genre, forceRefresh) }
    }

    private suspend fun chartLocked(cc: String, genre: PodcastGenre?, forceRefresh: Boolean): ChartResult {
        val cached = withContext(Dispatchers.IO) { cache.get(cc, genre) }?.takeIf { it.items.isNotEmpty() }
        val now = clock()
        if (!forceRefresh && cached != null && now - cached.fetchedAtMs in 0 until TTL_MS) {
            return ChartResult(cached.items, cached.fetchedAtMs, cached.country ?: cc)
        }
        return try {
            val (country, items) = loadWithFallback(cc, genre)
            withContext(Dispatchers.IO) { cache.put(cc, genre, CachedChart(now, items, country)) }
            ChartResult(items, now, country)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (cached != null) {
                ChartResult(cached.items, cached.fetchedAtMs, cached.country ?: cc, isStale = true)
            } else {
                throw e as? IOException ?: IOException("Chart failed", e)
            }
        }
    }

    /** Feed of a chart entry, looked up only when the listener opens it. */
    suspend fun lookup(collectionId: Long) = charts.lookup(collectionId, country)

    /**
     * The storefront's chart; when Apple has none for it (HTTP 400–404) or it is empty, the
     * US chart. Returns the country actually used.
     */
    private suspend fun loadWithFallback(cc: String, genre: PodcastGenre?): Pair<String, List<ChartPodcast>> {
        val primary = try {
            charts.top(cc, genre)
        } catch (e: ChartHttpException) {
            if (cc == FALLBACK_COUNTRY || e.code !in 400..404) throw e
            emptyList()
        }
        if (primary.isNotEmpty()) return cc to primary
        if (cc == FALLBACK_COUNTRY) throw IOException("Empty chart")
        val fallback = charts.top(FALLBACK_COUNTRY, genre)
        if (fallback.isEmpty()) throw IOException("Empty chart")
        return FALLBACK_COUNTRY to fallback
    }

    companion object {
        const val TTL_MS = 12L * 60 * 60 * 1000
        const val FALLBACK_COUNTRY = StoreCountry.FALLBACK
    }
}
