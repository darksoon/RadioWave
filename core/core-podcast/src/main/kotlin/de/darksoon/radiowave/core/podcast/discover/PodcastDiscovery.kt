// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

/** A chart as shown: [isStale] when the network failed and an older copy is shown instead. */
data class ChartResult(
    val items: List<ChartPodcast>,
    val fetchedAtMs: Long,
    val isStale: Boolean = false,
)

/**
 * Charts with a local cache: a chart younger than [TTL_MS] is served from the device; an
 * older one is re-loaded and, if that fails (offline), shown anyway with [ChartResult.isStale].
 * Metadata requests like these do not fall under the Wi-Fi-only download rule — the same as
 * the podcast search.
 */
class PodcastDiscovery internal constructor(
    private val charts: PodcastCharts,
    private val cache: ChartsCache,
    private val countryProvider: () -> String = ::deviceStoreCountry,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(charts: PodcastCharts, cacheDir: java.io.File, json: kotlinx.serialization.json.Json) :
        this(charts, ChartsCache(cacheDir, json))

    private val mutex = Mutex()

    /** Storefront used for charts and lookups (device region, `us` when it has none). */
    val country: String get() = countryProvider()

    /** Throws [IOException] only when the network failed and nothing is cached. */
    suspend fun chart(genre: PodcastGenre?, forceRefresh: Boolean = false): ChartResult = mutex.withLock {
        val cc = country
        val cached = withContext(Dispatchers.IO) { cache.get(cc, genre) }
        val now = clock()
        if (!forceRefresh && cached != null && now - cached.fetchedAtMs in 0 until TTL_MS) {
            return@withLock ChartResult(cached.items, cached.fetchedAtMs)
        }
        try {
            val items = loadWithFallback(cc, genre)
            val fresh = CachedChart(fetchedAtMs = now, items = items)
            withContext(Dispatchers.IO) { cache.put(cc, genre, fresh) }
            ChartResult(items, now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (cached != null) {
                ChartResult(cached.items, cached.fetchedAtMs, isStale = true)
            } else {
                throw e as? IOException ?: IOException("Chart failed", e)
            }
        }
    }

    /** Feed of a chart entry, looked up only when the listener opens or follows it. */
    suspend fun lookup(collectionId: Long) = charts.lookup(collectionId, country)

    private suspend fun loadWithFallback(cc: String, genre: PodcastGenre?): List<ChartPodcast> = try {
        charts.top(cc, genre)
    } catch (e: ChartHttpException) {
        // No Apple Podcasts storefront for this region: use the US charts instead.
        if (cc != FALLBACK_COUNTRY && e.code in 400..404) charts.top(FALLBACK_COUNTRY, genre) else throw e
    }

    companion object {
        const val TTL_MS = 12L * 60 * 60 * 1000
        const val FALLBACK_COUNTRY = "us"
    }
}

/** Storefront for charts: the device region (as for the search), `us` when it has none. */
fun deviceStoreCountry(): String =
    Locale.getDefault().country.lowercase(Locale.ROOT).takeIf { it.length == 2 && it.all { c -> c in 'a'..'z' } }
        ?: PodcastDiscovery.FALLBACK_COUNTRY
