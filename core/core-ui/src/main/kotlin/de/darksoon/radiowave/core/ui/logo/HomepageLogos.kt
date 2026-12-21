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
import coil3.request.Options
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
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
 * Resolution + caching around [HomepageLogoResolver]:
 *  - nothing happens while [isEnabled] is false (privacy switch);
 *  - the homepage is only contacted when [isNetworkAllowed] (Wi-Fi-only rule) — cached
 *    results and cached images still show offline/on mobile data;
 *  - per homepage one resolution at a time, and at most [MAX_PARALLEL] homepages at once,
 *    so a long list of stations without logos doesn't fire dozens of requests in parallel;
 *  - results (also "nothing usable") persist in [HomepageLogoCache]; unreachable pages are
 *    only remembered for this process.
 */
class HomepageLogoLoader(
    private val resolver: HomepageLogoResolver,
    private val cache: HomepageLogoCache,
    private val isEnabled: () -> Boolean,
    private val isNetworkAllowed: () -> Boolean,
) {
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val unreachable = ConcurrentHashMap.newKeySet<String>()
    private val networkSlots = Semaphore(MAX_PARALLEL)

    suspend fun load(homepageUrl: String, diskCache: DiskCache?): HomepageLogoResolver.Logo? {
        if (!isEnabled()) return null
        val key = cacheKey(homepageUrl) ?: return null
        val mutex = locks.getOrPut(key) { Mutex() }
        return mutex.withLock { loadLocked(key, homepageUrl, diskCache) }
    }

    private suspend fun loadLocked(key: String, homepageUrl: String, diskCache: DiskCache?): HomepageLogoResolver.Logo? {
        when (val hit = cache.lookup(key)) {
            HomepageLogoCache.Lookup.NothingUsable -> return null
            is HomepageLogoCache.Lookup.Found -> {
                readDisk(diskCache, hit.imageUrl)?.let { return HomepageLogoResolver.Logo(hit.imageUrl, it, null) }
                if (!isNetworkAllowed()) return null
                val logo = networkSlots.withPermit { resolver.downloadImage(hit.imageUrl) }
                if (logo != null) {
                    writeDisk(diskCache, logo)
                    return logo
                }
                // The remembered image is gone: look at the homepage again.
                cache.remove(key)
            }
            HomepageLogoCache.Lookup.Unknown -> Unit
        }
        if (key in unreachable || !isNetworkAllowed()) return null
        return when (val outcome = networkSlots.withPermit { resolver.resolve(homepageUrl) }) {
            is HomepageLogoResolver.Outcome.Found -> {
                cache.putFound(key, outcome.logo.imageUrl)
                writeDisk(diskCache, outcome.logo)
                outcome.logo
            }
            HomepageLogoResolver.Outcome.NothingUsable -> {
                cache.putNothingUsable(key)
                null
            }
            HomepageLogoResolver.Outcome.Unreachable -> {
                unreachable += key
                null
            }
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

        /** Normalized homepage (scheme/host lower case, no fragment); null if not http(s). */
        fun cacheKey(homepageUrl: String): String? {
            val url = homepageUrl.trim().toHttpUrlOrNull() ?: return null
            if (url.scheme != "http" && url.scheme != "https") return null
            return url.newBuilder().fragment(null).build().toString()
        }

        private fun diskKey(imageUrl: String) = "homepage-logo:$imageUrl"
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
        val logo = loader.load(data.homepageUrl, imageLoader.diskCache)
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
    override fun key(data: HomepageLogo, options: Options): String = "homepage-logo:${data.homepageUrl}"
}

object HomepageLogos {
    private const val CACHE_FILE = "homepage_logos.tsv"

    /**
     * The app-wide Coil ImageLoader: Coil's defaults (network via OkHttp, memory + disk cache)
     * plus the [HomepageLogo] fetcher.
     */
    fun newImageLoader(
        context: Context,
        okHttpClient: OkHttpClient,
        isEnabled: () -> Boolean,
        isNetworkAllowed: () -> Boolean,
    ): ImageLoader {
        val appContext = context.applicationContext
        val loader = HomepageLogoLoader(
            resolver = HomepageLogoResolver(okHttpClient),
            cache = HomepageLogoCache(File(appContext.cacheDir, CACHE_FILE)),
            isEnabled = isEnabled,
            isNetworkAllowed = isNetworkAllowed,
        )
        return ImageLoader.Builder(appContext)
            .components {
                add(HomepageLogoKeyer())
                add(HomepageLogoFetcher.Factory(loader))
            }
            .build()
    }
}
