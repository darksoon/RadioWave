// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.preload

import android.os.SystemClock
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.StreamQualityResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resumeWithException

/** What [NeighborPreloadPolicy]'s caller drives; an interface so the scheduler is testable. */
interface NeighborWarmup {
    /** Prepares a switch to each of [stations] (at most [NeighborPreloadPolicy.MAX_NEIGHBORS]). */
    suspend fun warmUp(stations: List<Station>)

    /** Drops everything prepared so far. */
    fun clear()
}

/**
 * Prepares a switch to a neighbouring station without downloading audio:
 *
 *  1. **Stream choice** — [StreamQualityResolver] looks up the station's other streams in the
 *     directory once per station and process (up to 1.5 s on the first start). Done ahead,
 *     the switch finds the answer in the cache.
 *  2. **Redirects and DNS** — follows the stream URL's redirects (a redirect has no body;
 *     the final stream response is only requested on the first visit and closed right after
 *     its headers), which also puts the edge server's address into the system DNS cache.
 *     The target is stored in [PreloadedRedirects], which the player's HTTP client uses once.
 *
 * Deliberately not done: buffering audio of the neighbour (Media3's preload manager or a
 * second player). A live stream keeps running, so pre-buffered audio is stale; Icecast and
 * Shoutcast servers drop clients that stop reading; and it would download the neighbours
 * continuously. See the PR / CHANGELOG for the reasoning.
 */
@Singleton
class StationPreloader internal constructor(
    private val resolveStream: suspend (Station, Boolean) -> Station,
    private val redirects: PreloadedRedirects,
    private val clientProvider: () -> OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
    private val routeRecheckMs: Long = ROUTE_RECHECK_MS,
) : NeighborWarmup {

    @Inject
    constructor(
        streamQualityResolver: StreamQualityResolver,
        redirects: PreloadedRedirects,
    ) : this(
        resolveStream = { station, automotive -> streamQualityResolver.resolve(station, automotive) },
        redirects = redirects,
        clientProvider = { defaultClient },
    )

    /**
     * Cancellable at any point: a running request is aborted, and a result that arrives after
     * [clear] (e.g. the phone just left Wi-Fi) is thrown away instead of stored.
     */
    override suspend fun warmUp(stations: List<Station>) = withContext(ioDispatcher) {
        val generation = redirects.generation()
        for (station in stations.take(NeighborPreloadPolicy.MAX_NEIGHBORS)) {
            ensureActive()
            // The phone (in-app skip) and the playback service (Android Auto, notification)
            // start with different quality caps; prepare both streams if they differ.
            val urls = listOf(false, true)
                .map { automotive -> resolveSafely(station, automotive).streamUrl }
                .distinct()
            for (url in urls) {
                ensureActive()
                val target = finalUrl(url) ?: continue
                ensureActive()
                redirects.put(url, target, startedInGeneration = generation)
            }
        }
    }

    override fun clear() {
        redirects.clear()
    }

    private suspend fun resolveSafely(station: Station, automotive: Boolean): Station =
        try {
            resolveStream(station, automotive)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            station
        }

    private class Route(val streamUrl: String, val checkedAtMs: Long)

    /**
     * Where each prepared URL ended up last time: the final URL, or the URL itself for a
     * direct stream. Lets a refresh skip the stream request (see [finalUrl]). Bounded; an
     * entry older than [routeRecheckMs] is checked with a full request again.
     */
    private val knownRoutes = object : LinkedHashMap<String, Route>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Route>?): Boolean =
            size > MAX_KNOWN_ROUTES
    }

    private fun knownRoute(start: HttpUrl): String? = synchronized(knownRoutes) {
        val route = knownRoutes[start.toString()] ?: return@synchronized null
        if (nowMs() - route.checkedAtMs >= routeRecheckMs) {
            knownRoutes.remove(start.toString())
            null
        } else {
            route.streamUrl
        }
    }

    /**
     * Follows up to [MAX_REDIRECTS] redirects of [url] and returns where the stream really
     * is — or null if there's nothing to shorten (no redirect, error, unsupported scheme).
     * Never stores a redirect from https to plain http.
     *
     * Only the first visit of a URL (and again after [routeRecheckMs]) requests the stream
     * itself (its response is closed right after the headers). Refreshes in between re-check
     * the redirects, but when they lead to the already known stream address — or the URL is
     * a known direct stream — they only look up its host name, which keeps the DNS answer
     * fresh without any audio data.
     */
    internal suspend fun finalUrl(url: String): String? {
        val start = url.trim().toHttpUrlOrNull() ?: return null
        val known = knownRoute(start)
        if (known == start.toString()) {
            lookUpHost(start)
            return null
        }
        var current: HttpUrl = start
        repeat(MAX_REDIRECTS + 1) {
            if (current != start && current.toString() == known) {
                lookUpHost(current)
                return current.toString()
            }
            val request = Request.Builder()
                .url(current)
                .header("User-Agent", USER_AGENT)
                .header("Icy-MetaData", "1")
                .build()
            val response = try {
                clientProvider().newCall(request).await()
            } catch (_: IOException) {
                return null
            } catch (_: IllegalArgumentException) {
                return null
            }
            // Closing right after the headers: for a live stream that ends the connection
            // before more than the first few kilobytes arrive.
            response.use {
                when {
                    it.isRedirect -> {
                        val location = it.header("Location") ?: return null
                        val next = current.resolve(location) ?: return null
                        if (current.isHttps && !next.isHttps) return null
                        current = next
                    }
                    it.isSuccessful -> {
                        val streamUrl = current.toString()
                        synchronized(knownRoutes) { knownRoutes[start.toString()] = Route(streamUrl, nowMs()) }
                        return streamUrl.takeIf { current != start }
                    }
                    else -> return null
                }
            }
        }
        return null
    }

    /** Like `execute()`, but a cancelled coroutine aborts the request at once. */
    private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resume(response) { _, value, _ -> value.close() }
                }
            },
        )
    }

    private fun lookUpHost(url: HttpUrl) {
        try {
            clientProvider().dns.lookup(url.host)
        } catch (_: IOException) {
            // Not resolvable right now; the player will try again itself.
        }
    }

    companion object {
        private const val MAX_REDIRECTS = 5
        private const val MAX_KNOWN_ROUTES = 16

        /** A known direct stream / final address is requested again after this time. */
        const val ROUTE_RECHECK_MS = 60 * 60_000L
        private const val USER_AGENT = "RadioWave/1.0"

        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .callTimeout(8, TimeUnit.SECONDS)
                .build()
        }
    }
}
