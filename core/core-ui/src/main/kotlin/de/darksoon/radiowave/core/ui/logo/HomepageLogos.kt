// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.logo

import android.content.Context
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.Options
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okio.Buffer

/**
 * Coil model for "the logo found on this station homepage". Used by [StationLogoImage]
 * when the directory has no favicon or the favicon does not load.
 */
data class HomepageLogo(val homepageUrl: String)

/**
 * Resolution + caching around [HomepageLogoSource]:
 *  - nothing happens while [isEnabled] is false (privacy switch; read from the settings
 *    store each time, so a cold start never contacts a homepage before the switch is known);
 *  - the homepage is only contacted when [isNetworkAllowed] (validated internet, Wi-Fi-only
 *    rule) — cached results and cached images still show offline/on mobile data;
 *  - per homepage one resolution at a time, and at most [MAX_PARALLEL] homepages at once,
 *    so a long list of stations without logos doesn't fire dozens of requests in parallel;
 *  - results (also "nothing usable") persist in [HomepageLogoCache], written in batches;
 *    unreachable pages are skipped for [UNREACHABLE_RETRY_MS] (in memory only).
 */
class HomepageLogoLoader(
    private val source: HomepageLogoSource,
    private val cache: HomepageLogoCache,
    private val isEnabled: suspend () -> Boolean,
    private val isNetworkAllowed: suspend () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val flushScope: CoroutineScope? = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val unreachableSince = ConcurrentHashMap<String, Long>()
    private val networkSlots = Semaphore(MAX_PARALLEL)
    private val flushPending = AtomicBoolean(false)

    /** Without [allowNetwork] only a logo already stored is returned. */
    suspend fun load(
        homepageUrl: String,
        diskCache: DiskCache?,
        allowNetwork: Boolean = true,
    ): HomepageLogoResolver.Logo? {
        if (!isEnabled()) return null
        val key = cacheKey(homepageUrl) ?: return null
        val mutex = locks.getOrPut(key) { Mutex() }
        return mutex.withLock { loadLocked(key, homepageUrl, diskCache, allowNetwork) }
    }

    private suspend fun loadLocked(
        key: String,
        homepageUrl: String,
        diskCache: DiskCache?,
        allowNetwork: Boolean,
    ): HomepageLogoResolver.Logo? {
        when (val hit = cache.lookup(key)) {
            HomepageLogoCache.Lookup.NothingUsable -> return null
            is HomepageLogoCache.Lookup.Found -> {
                readDisk(diskCache, hit.imageUrl)?.let { return HomepageLogoResolver.Logo(hit.imageUrl, it, null) }
                if (!allowNetwork || !isNetworkAllowed()) return null
                val logo = networkSlots.withPermit { source.downloadImage(hit.imageUrl) }
                if (logo != null) {
                    writeDisk(diskCache, logo)
                    return logo
                }
                // The remembered image is gone: look at the homepage again.
                cache.remove(key)
                scheduleFlush()
            }
            HomepageLogoCache.Lookup.Unknown -> Unit
        }
        unreachableSince[key]?.let { since ->
            val age = clock() - since
            if (age in 0 until UNREACHABLE_RETRY_MS) return null
            unreachableSince.remove(key)
        }
        if (!allowNetwork || !isNetworkAllowed()) return null
        return when (val outcome = networkSlots.withPermit { source.resolve(homepageUrl) }) {
            is HomepageLogoResolver.Outcome.Found -> {
                cache.putFound(key, outcome.logo.imageUrl)
                scheduleFlush()
                writeDisk(diskCache, outcome.logo)
                outcome.logo
            }
            HomepageLogoResolver.Outcome.NothingUsable -> {
                cache.putNothingUsable(key)
                scheduleFlush()
                null
            }
            HomepageLogoResolver.Outcome.Unreachable -> {
                unreachableSince[key] = clock()
                null
            }
        }
    }

    /**
     * Switch turned off: forget all results and drop the cached logo bytes (disk and memory)
     * that came from homepages.
     */
    fun clearAll(diskCache: DiskCache?, memoryCache: MemoryCache?) {
        runCatching {
            if (diskCache != null) {
                cache.foundImageUrls().forEach { url -> diskCache.remove(diskKey(url)) }
            }
            memoryCache?.keys
                ?.filter { it.key.startsWith(MEMORY_KEY_PREFIX) }
                ?.forEach { memoryCache.remove(it) }
        }
        cache.clear()
        unreachableSince.clear()
    }

    /** Writes the result file now (tests, shutdown). */
    fun flush() = cache.flush()

    private fun scheduleFlush() {
        val scope = flushScope
        if (scope == null) {
            cache.flush()
            return
        }
        if (!flushPending.compareAndSet(false, true)) return
        scope.launch {
            delay(FLUSH_DELAY_MS)
            flushPending.set(false)
            cache.flush()
        }
    }

    private fun readDisk(diskCache: DiskCache?, imageUrl: String): ByteArray? {
        diskCache ?: return null
        return runCatching {
            diskCache.openSnapshot(diskKey(imageUrl))?.use { snapshot ->
                diskCache.fileSystem.read(snapshot.data) { readByteArray() }
            }
        }.getOrNull()
    }

    private fun writeDisk(diskCache: DiskCache?, logo: HomepageLogoResolver.Logo) {
        diskCache ?: return
        runCatching {
            val editor = diskCache.openEditor(diskKey(logo.imageUrl)) ?: return
            try {
                diskCache.fileSystem.write(editor.data) { write(logo.bytes) }
                editor.commit()
            } catch (error: Exception) {
                editor.abort()
                throw error
            }
        }
    }

    companion object {
        private const val MAX_PARALLEL = 3
        const val UNREACHABLE_RETRY_MS = 10 * 60_000L
        private const val FLUSH_DELAY_MS = 3_000L
        internal const val MEMORY_KEY_PREFIX = "homepage-logo:"

        /** Normalized homepage (scheme/host lower case, no fragment); null if not http(s). */
        fun cacheKey(homepageUrl: String): String? {
            val url = homepageUrl.trim().toHttpUrlOrNull() ?: return null
            if (url.scheme != "http" && url.scheme != "https") return null
            return url.newBuilder().fragment(null).build().toString()
        }

        private fun diskKey(imageUrl: String) = "homepage-logo-image:$imageUrl"
    }
}

/** Coil fetcher for [HomepageLogo]. Fails (→ the caller's placeholder) when nothing is found. */
class HomepageLogoFetcher(
    private val data: HomepageLogo,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val loader: HomepageLogoLoader,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val logo = loader.load(data.homepageUrl, imageLoader.diskCache, options.networkCachePolicy.readEnabled)
            ?: throw IOException("No logo found on the station homepage")
        return SourceFetchResult(
            source = ImageSource(Buffer().write(logo.bytes), options.fileSystem),
            mimeType = logo.mimeType,
            dataSource = DataSource.NETWORK,
        )
    }

    class Factory(private val loader: HomepageLogoLoader) : Fetcher.Factory<HomepageLogo> {
        override fun create(data: HomepageLogo, options: Options, imageLoader: ImageLoader): Fetcher =
            HomepageLogoFetcher(data, options, imageLoader, loader)
    }
}

/** Memory-cache key, so a resolved homepage logo is decoded once per size like any URL. */
class HomepageLogoKeyer : Keyer<HomepageLogo> {
    override fun key(data: HomepageLogo, options: Options): String =
        HomepageLogoLoader.MEMORY_KEY_PREFIX + data.homepageUrl
}

object HomepageLogos {
    private const val CACHE_FILE = "homepage_logos.tsv"

    fun createLoader(
        context: Context,
        okHttpClient: OkHttpClient,
        isEnabled: suspend () -> Boolean,
        isNetworkAllowed: suspend () -> Boolean,
    ): HomepageLogoLoader = HomepageLogoLoader(
        source = HomepageLogoResolver(okHttpClient),
        cache = HomepageLogoCache(File(context.applicationContext.cacheDir, CACHE_FILE)),
        isEnabled = isEnabled,
        isNetworkAllowed = isNetworkAllowed,
    )

    /**
     * The app-wide Coil ImageLoader: Coil's defaults (network via OkHttp, memory + disk cache)
     * plus the [HomepageLogo] fetcher.
     */
    fun newImageLoader(context: Context, loader: HomepageLogoLoader): ImageLoader =
        ImageLoader.Builder(context.applicationContext)
            .components {
                add(HomepageLogoKeyer())
                add(HomepageLogoFetcher.Factory(loader))
            }
            .build()
}
