// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Downloads a feed. An interface so the repository can be tested without a network. */
interface FeedFetcher {
    suspend fun fetch(url: String, etag: String? = null, lastModified: String? = null): FeedFetchResult
}

sealed interface FeedFetchResult {
    data class Success(
        val bytes: ByteArray,
        /** URL the content finally came from (after redirects). */
        val finalUrl: String,
        /** True when every redirect on the way was permanent (301/308): store [finalUrl]. */
        val permanentlyMoved: Boolean,
        val etag: String?,
        val lastModified: String?,
    ) : FeedFetchResult {
        override fun equals(other: Any?): Boolean = this === other
        override fun hashCode(): Int = System.identityHashCode(this)
    }

    /** 304: the stored episodes are current. */
    data class NotModified(val finalUrl: String, val permanentlyMoved: Boolean) : FeedFetchResult

    data class HttpError(val code: Int) : FeedFetchResult

    data class NetworkError(val cause: IOException) : FeedFetchResult

    data object TooLarge : FeedFetchResult
}

/**
 * Loads the feed straight from the publisher's server — there is no RadioWave proxy, so the
 * feed host sees the device's IP address and the `RadioWave/1.0` user agent, as with any
 * podcast app. Conditional requests (ETag / Last-Modified) keep refreshes cheap.
 */
class OkHttpFeedFetcher(
    client: OkHttpClient,
    private val maxBytes: Long = MAX_FEED_BYTES,
) : FeedFetcher {

    // Whole-call limit for feeds only (a slow-drip server must not hang a refresh forever);
    // episode audio uses the shared client without it.
    private val client = client.newBuilder().callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()

    override suspend fun fetch(url: String, etag: String?, lastModified: String?): FeedFetchResult =
        withContext(Dispatchers.IO) {
            val request = try {
                Request.Builder()
                    .url(url)
                    .header("Accept", "application/rss+xml, application/xml;q=0.9, text/xml;q=0.8, */*;q=0.5")
                    .apply {
                        etag?.let { header("If-None-Match", it) }
                        lastModified?.let { header("If-Modified-Since", it) }
                    }
                    .build()
            } catch (e: IllegalArgumentException) {
                return@withContext FeedFetchResult.NetworkError(IOException("Invalid URL", e))
            }
            try {
                client.newCall(request).execute().use { response -> handle(response) }
            } catch (e: IOException) {
                FeedFetchResult.NetworkError(e)
            }
        }

    private fun handle(response: Response): FeedFetchResult {
        val finalUrl = response.request.url.toString()
        val moved = isPermanentRedirectChain(response)
        if (response.code == 304) return FeedFetchResult.NotModified(finalUrl, moved)
        if (!response.isSuccessful) return FeedFetchResult.HttpError(response.code)
        val body = response.body
        val declared = body.contentLength()
        if (declared > maxBytes) return FeedFetchResult.TooLarge
        val out = ByteArrayOutputStream(if (declared in 1..maxBytes) declared.toInt() else 64 * 1024)
        body.byteStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) return FeedFetchResult.TooLarge
                out.write(buffer, 0, read)
            }
        }
        return FeedFetchResult.Success(
            bytes = out.toByteArray(),
            finalUrl = finalUrl,
            permanentlyMoved = moved,
            etag = response.header("ETag"),
            lastModified = response.header("Last-Modified"),
        )
    }

    companion object {
        /** Large feeds with thousands of items reach a few MB; above this it is not a feed. */
        const val MAX_FEED_BYTES = 25L * 1024 * 1024
        const val CALL_TIMEOUT_SECONDS = 90L

        /** True when the response was reached only through 301/308 redirects. */
        fun isPermanentRedirectChain(response: Response): Boolean {
            var prior = response.priorResponse ?: return false
            while (true) {
                if (prior.code != 301 && prior.code != 308) return false
                prior = prior.priorResponse ?: return true
            }
        }
    }
}
