// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.net

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Loads the first bytes of a URL the app did not choose itself (a feed recommended inside
 * another feed). Only https to public addresses: [PublicOnlyDns] filters every lookup,
 * redirects are followed by hand (at most [MAX_REDIRECTS]) and each target is checked
 * against [urlPolicy] again. Cancelling the coroutine cancels the HTTP call.
 */
class SafeHeadFetcher(
    client: OkHttpClient,
    private val urlPolicy: (HttpUrl) -> Boolean = PublicAddressPolicy::isAllowedUrl,
    dns: Dns = PublicOnlyDns(),
) {
    private val client = client.newBuilder()
        .dns(dns)
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /** Up to [maxBytes] of the body, or null (not allowed, HTTP error, too many redirects). */
    suspend fun fetch(url: String, maxBytes: Long, accept: String): ByteArray? {
        var current = url.toHttpUrlOrNull() ?: return null
        for (hop in 0..MAX_REDIRECTS) {
            if (!urlPolicy(current)) return null
            val request = Request.Builder().url(current).header("Accept", accept).build()
            when (val result = client.newCall(request).awaitHead(maxBytes)) {
                is Hop.Body -> return result.bytes
                is Hop.Redirect -> current = current.resolve(result.location) ?: return null
                Hop.Failed -> return null
            }
        }
        return null
    }

    private sealed interface Hop {
        class Body(val bytes: ByteArray) : Hop
        class Redirect(val location: String) : Hop
        data object Failed : Hop
    }

    /** Runs the call on OkHttp's dispatcher and reads the body there, so cancel() stops both. */
    private suspend fun Call.awaitHead(maxBytes: Long): Hop = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val hop = try {
                    response.use { readHop(it, maxBytes) }
                } catch (e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                    return
                }
                if (continuation.isActive) continuation.resume(hop)
            }
        })
    }

    private fun readHop(response: Response, maxBytes: Long): Hop {
        if (response.isRedirect) {
            return response.header("Location")?.let { Hop.Redirect(it) } ?: Hop.Failed
        }
        if (!response.isSuccessful) return Hop.Failed
        val source = response.body.source()
        source.request(maxBytes)
        return Hop.Body(source.buffer.readByteArray(minOf(source.buffer.size, maxBytes)))
    }

    companion object {
        const val MAX_REDIRECTS = 3
        private const val CALL_TIMEOUT_SECONDS = 20L
    }
}
