// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.preload

import android.os.SystemClock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Redirect targets that [StationPreloader] looked up for the neighbouring stations, applied
 * by the stream client (see `PlayerControllerImpl.streamHttpClient`).
 *
 * Many station URLs first answer with a redirect to a load-balanced edge server
 * (often on another host: new DNS lookup, new TCP/TLS handshake). When the user switches to
 * a preloaded neighbour, the player's first request goes straight to the known target.
 *
 * Safety rules:
 *  - one shot: an entry is removed when used, so a reconnect always asks the original URL;
 *  - short life ([ttlMs]): edge servers and tokenised URLs change;
 *  - if the shortcut fails (error status, connection error, or no connection within
 *    [SHORTCUT_CONNECT_TIMEOUT_MS]) the original request is made instead, transparently —
 *    the player never sees the difference;
 *  - at most [maxEntries] entries; [clear] on network change and when preloading stops.
 *    A preparation still running while [clear] happens cannot bring its result back
 *    ([generation]).
 */
@Singleton
class PreloadedRedirects internal constructor(
    private val ttlMs: Long,
    private val maxEntries: Int,
    private val nowMs: () -> Long,
) : Interceptor {

    @Inject
    constructor() : this(ttlMs = DEFAULT_TTL_MS, maxEntries = DEFAULT_MAX_ENTRIES, nowMs = SystemClock::elapsedRealtime)

    private data class Entry(val target: String, val expiresAtMs: Long)

    private val entries = LinkedHashMap<String, Entry>()
    private var generation = 0L

    /** Changes with every [clear]; a preparation passes the value it started with to [put]. */
    fun generation(): Long = synchronized(entries) { generation }

    /**
     * Remembers that [originalUrl] currently redirects to [targetUrl] — unless [clear] was
     * called since [startedInGeneration] (default: no check). Returns whether it was stored.
     */
    fun put(originalUrl: String, targetUrl: String, startedInGeneration: Long? = null): Boolean {
        val key = normalize(originalUrl) ?: return false
        val target = normalize(targetUrl) ?: return false
        if (key == target) return false
        synchronized(entries) {
            if (startedInGeneration != null && startedInGeneration != generation) return false
            entries.remove(key)
            entries[key] = Entry(target, nowMs() + ttlMs)
            while (entries.size > maxEntries) {
                entries.remove(entries.keys.first())
            }
        }
        return true
    }

    /** The target for [originalUrl] if still fresh, and removes it (one shot). */
    fun take(originalUrl: String): String? {
        val key = normalize(originalUrl) ?: return null
        synchronized(entries) {
            val entry = entries.remove(key) ?: return null
            return entry.target.takeIf { nowMs() < entry.expiresAtMs }
        }
    }

    /** Fresh entries, without consuming them (tests, logging). */
    fun size(): Int = synchronized(entries) {
        val now = nowMs()
        entries.values.count { now < it.expiresAtMs }
    }

    fun clear() {
        synchronized(entries) {
            entries.clear()
            generation++
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.method != "GET") return chain.proceed(request)
        val target = take(request.url.toString())?.toHttpUrlOrNull() ?: return chain.proceed(request)
        val shortcut = try {
            // A prepared edge server that doesn't answer quickly is not worth waiting for.
            chain
                .withConnectTimeout(SHORTCUT_CONNECT_TIMEOUT_MS.toInt(), TimeUnit.MILLISECONDS)
                .proceed(request.newBuilder().url(target).build())
        } catch (error: IOException) {
            if (chain.call().isCanceled()) throw error
            null
        }
        if (shortcut != null && shortcut.isSuccessful) return shortcut
        shortcut?.close()
        return chain.proceed(request)
    }

    private fun normalize(url: String): String? = url.trim().toHttpUrlOrNull()?.toString()

    companion object {
        /** Matches [StationPreloader]'s refresh interval plus a margin. */
        const val DEFAULT_TTL_MS = 4 * 60_000L
        const val DEFAULT_MAX_ENTRIES = 4

        /** Connect limit for the prepared target; after it the original URL is asked. */
        const val SHORTCUT_CONNECT_TIMEOUT_MS = 2_000L
    }
}
