// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.network.failover

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Sends Radio Browser API calls to a concrete server from [pool] instead of the
 * round-robin placeholder host the Retrofit base URL uses. A connection failure,
 * timeout or 5xx answer transparently retries the same request on the next
 * server; 2xx–4xx answers are final (a 404 is the server working correctly).
 *
 * Each server is tried at most once per call. Non-idempotent calls (the click /
 * vote POSTs) get at most [maxNonIdempotentAttempts] servers so a slow server
 * that did register the call isn't followed by a whole chain of duplicates.
 * Requests to any other host pass through untouched.
 *
 * Every attempt except the last runs with a short connect timeout and, for small GET
 * requests, a short read timeout ([attemptConnectTimeoutMs], [attemptReadTimeoutMs]) so a server that accepts the
 * connection but never answers costs seconds, not the client's full read timeout. The
 * last attempt keeps [lastAttemptConnectTimeoutMs] and the client's read timeout, so a
 * merely slow last server still gets its chance. A timeout never exceeds the client's
 * own configuration.
 */
class RadioBrowserFailoverInterceptor(
    private val pool: RadioBrowserServerPool,
    private val userAgent: String,
    private val placeholderHost: String = PLACEHOLDER_HOST,
    private val maxAttempts: Int = 4,
    private val maxNonIdempotentAttempts: Int = 2,
    private val attemptConnectTimeoutMs: Int = ATTEMPT_CONNECT_TIMEOUT_MS,
    private val attemptReadTimeoutMs: Int = ATTEMPT_READ_TIMEOUT_MS,
    private val lastAttemptConnectTimeoutMs: Int = LAST_ATTEMPT_CONNECT_TIMEOUT_MS,
    private val onServerConfirmed: (HttpUrl) -> Unit = {},
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (!original.url.host.equals(placeholderHost, ignoreCase = true)) {
            return chain.proceed(original)
        }
        val idempotent = original.method == "GET" || original.method == "HEAD"
        val shortReadAllowed = idempotent && original.url.encodedPath.trimEnd('/') != FULL_DIRECTORY_PATH
        val servers = pool.candidates()
            .take(if (idempotent) maxAttempts else maxNonIdempotentAttempts)
        var lastFailure: IOException? = null
        for ((index, server) in servers.withIndex()) {
            val request = original.newBuilder()
                .url(
                    original.url.newBuilder()
                        .scheme(server.scheme)
                        .host(server.host)
                        .port(server.port)
                        .build(),
                )
                .header("User-Agent", userAgent)
                .build()
            val attemptChain = if (index < servers.lastIndex) {
                val short = chain
                    .withConnectTimeout(capped(attemptConnectTimeoutMs, chain.connectTimeoutMillis()), TimeUnit.MILLISECONDS)
                // The read timeout also covers reading the body after this interceptor has
                // returned. Only shorten it for small idempotent reads: a POST (click count)
                // must not be repeated early, and the full directory download (mirror) may
                // stall briefly mid-body on a weak mobile connection.
                if (shortReadAllowed) {
                    short.withReadTimeout(capped(attemptReadTimeoutMs, chain.readTimeoutMillis()), TimeUnit.MILLISECONDS)
                } else {
                    short
                }
            } else {
                chain.withConnectTimeout(capped(lastAttemptConnectTimeoutMs, chain.connectTimeoutMillis()), TimeUnit.MILLISECONDS)
            }
            val response = try {
                attemptChain.proceed(request)
            } catch (e: IOException) {
                // A cancelled call (screen left, coroutine cancelled) is not a server fault.
                if (chain.call().isCanceled()) throw e
                pool.reportFailure(server)
                lastFailure = e
                continue
            }
            if (response.code >= 500) {
                pool.reportFailure(server)
                if (index < servers.lastIndex) {
                    response.close()
                    continue
                }
                return response
            }
            pool.reportSuccess(server)
            onServerConfirmed(server)
            return response
        }
        throw lastFailure ?: IOException("No Radio Browser server available")
    }

    /** [wanted], but never longer than the client's [configured] value (0 = no limit). */
    private fun capped(wanted: Int, configured: Int): Int =
        if (configured <= 0) wanted else minOf(wanted, configured)

    companion object {
        /** Host of the Retrofit base URL; it only marks requests this interceptor routes. */
        const val PLACEHOLDER_HOST = "all.api.radio-browser.info"
        const val ATTEMPT_CONNECT_TIMEOUT_MS = 4_000
        const val ATTEMPT_READ_TIMEOUT_MS = 6_000
        private const val FULL_DIRECTORY_PATH = "/json/stations"
        const val LAST_ATTEMPT_CONNECT_TIMEOUT_MS = 8_000
    }
}
