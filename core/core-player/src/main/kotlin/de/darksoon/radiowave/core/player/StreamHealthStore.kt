// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Small, purely local memory about how streams behaved on this device. Nothing leaves the
 * phone; it lives in a private SharedPreferences file (no Room table).
 *
 *  1. **Start reliability per stream URL** — successful starts (the URL reached READY) and
 *     failed starts (given up before it ever played; drop-outs after READY and silent
 *     streams do not count). Used to prefer the most reliable variant when a station has
 *     several ([isUnreliable], [score]). Records fade: one not touched for [STATS_TTL_MS]
 *     is ignored, and "unreliable" lasts only [UNRELIABLE_TTL_MS] after the last failure,
 *     so a stream that was broken for a while gets a new chance.
 *  2. **Adaptive buffer per station** — a station that ran its buffer dry at least
 *     [REBUFFER_LIMIT] times within [REBUFFER_WINDOW_MS] gets the larger buffer profile on
 *     its next start, remembered for [BOOST_TTL_MS] ([recordRebuffer], [isBufferBoosted]).
 *
 * Writes happen only on those events (a few per session), never on a timer.
 */
@Singleton
class StreamHealthStore internal constructor(
    private val prefsProvider: () -> SharedPreferences?,
    private val elapsedClock: () -> Long = SystemClock::elapsedRealtime,
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        prefsProvider = { context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) },
    )

    private val prefs: SharedPreferences? by lazy { runCatching { prefsProvider() }.getOrNull() }

    // In-memory fallbacks/caches (also all that exists when prefs are unavailable).
    private val stats = HashMap<String, UrlStats>()
    private var statsLoaded = false
    private val boostedUntil = HashMap<String, Long>()
    private var boostsLoaded = false
    private val rebufferTimes = HashMap<String, ArrayDeque<Long>>()

    data class UrlStats(val successes: Int, val failures: Int, val updatedAtMs: Long)

    // ---- 1. start reliability ---------------------------------------------------------

    @Synchronized
    fun recordStartSuccess(url: String) = update(url) { it.copy(successes = (it.successes + 1).coerceAtMost(MAX_COUNT)) }

    @Synchronized
    fun recordStartFailure(url: String) = update(url) { it.copy(failures = (it.failures + 1).coerceAtMost(MAX_COUNT)) }

    /** Loads the file once, off the main thread (called from a background dispatcher). */
    @Synchronized
    fun prewarm() {
        loadStats()
        loadBoosts()
    }

    @Synchronized
    fun stats(url: String): UrlStats? {
        loadStats()
        val s = stats[key(url)] ?: return null
        return s.takeIf { wallClock() - it.updatedAtMs <= STATS_TTL_MS }
    }

    /** Laplace-smoothed success rate, 0.5 for a stream that was never tried. */
    fun score(url: String): Double {
        val s = stats(url) ?: return 0.5
        return (s.successes + 1.0) / (s.successes + s.failures + 2.0)
    }

    /** Failed clearly more often than it worked, not just once, and within the last day. */
    fun isUnreliable(url: String): Boolean {
        val s = stats(url) ?: return false
        if (wallClock() - s.updatedAtMs > UNRELIABLE_TTL_MS) return false
        return s.failures >= UNRELIABLE_MIN_FAILURES && s.failures > s.successes * 2
    }

    private fun update(url: String, change: (UrlStats) -> UrlStats) {
        if (url.isBlank()) return
        loadStats()
        val k = key(url)
        // An expired record starts from zero instead of carrying old failures along.
        val current = stats[k]?.takeIf { wallClock() - it.updatedAtMs <= STATS_TTL_MS } ?: UrlStats(0, 0, 0L)
        val next = change(current).copy(updatedAtMs = wallClock())
        stats[k] = next
        if (stats.size > MAX_URL_ENTRIES) {
            stats.entries.sortedBy { it.value.updatedAtMs }
                .take(stats.size - MAX_URL_ENTRIES)
                .map { it.key }
                .forEach { stale ->
                    stats.remove(stale)
                    prefs?.edit()?.remove(URL_PREFIX + stale)?.apply()
                }
        }
        prefs?.edit()?.putString(URL_PREFIX + k, "${next.successes},${next.failures},${next.updatedAtMs}")?.apply()
    }

    private fun loadStats() {
        if (statsLoaded) return
        statsLoaded = true
        val all = runCatching { prefs?.all }.getOrNull() ?: return
        for ((k, v) in all) {
            if (!k.startsWith(URL_PREFIX) || v !is String) continue
            val parts = v.split(',')
            val parsed = runCatching { UrlStats(parts[0].toInt(), parts[1].toInt(), parts[2].toLong()) }.getOrNull() ?: continue
            stats[k.removePrefix(URL_PREFIX)] = parsed
        }
    }

    // ---- 2. adaptive buffer -----------------------------------------------------------

    /**
     * A rebuffer (buffer ran empty while playing) of [stationKey]. Returns true when this
     * one switched the station to the larger buffer.
     */
    @Synchronized
    fun recordRebuffer(stationKey: String): Boolean {
        if (stationKey.isBlank()) return false
        val now = elapsedClock()
        val times = rebufferTimes.getOrPut(stationKey) { ArrayDeque() }
        while (times.isNotEmpty() && now - times.first() > REBUFFER_WINDOW_MS) times.removeFirst()
        times.addLast(now)
        if (times.size < REBUFFER_LIMIT) return false
        times.clear()
        val alreadyBoosted = isBufferBoostedLocked(stationKey)
        val until = wallClock() + BOOST_TTL_MS
        boostedUntil[stationKey] = until
        prefs?.edit()?.putLong(BOOST_PREFIX + stationKey, until)?.apply()
        pruneBoosts()
        return !alreadyBoosted
    }

    @Synchronized
    fun isBufferBoosted(stationKey: String?): Boolean =
        stationKey != null && isBufferBoostedLocked(stationKey)

    private fun isBufferBoostedLocked(stationKey: String): Boolean {
        loadBoosts()
        val until = boostedUntil[stationKey] ?: return false
        if (until > wallClock()) return true
        boostedUntil.remove(stationKey)
        prefs?.edit()?.remove(BOOST_PREFIX + stationKey)?.apply()
        return false
    }

    private fun loadBoosts() {
        if (boostsLoaded) return
        boostsLoaded = true
        val all = runCatching { prefs?.all }.getOrNull() ?: return
        for ((k, v) in all) {
            if (k.startsWith(BOOST_PREFIX) && v is Long) boostedUntil[k.removePrefix(BOOST_PREFIX)] = v
        }
    }

    private fun pruneBoosts() {
        if (boostedUntil.size <= MAX_BOOST_ENTRIES) return
        boostedUntil.entries.sortedBy { it.value }
            .take(boostedUntil.size - MAX_BOOST_ENTRIES)
            .map { it.key }
            .forEach {
                boostedUntil.remove(it)
                prefs?.edit()?.remove(BOOST_PREFIX + it)?.apply()
            }
    }

    /** Stable short key; the full URL is not needed and may carry tokens. */
    private fun key(url: String): String = Integer.toHexString(url.trim().hashCode()) + url.trim().length.toString(16)

    companion object {
        private const val PREFS_NAME = "stream_health"
        private const val URL_PREFIX = "u:"
        private const val BOOST_PREFIX = "b:"
        private const val MAX_COUNT = 1_000
        private const val MAX_URL_ENTRIES = 300
        private const val MAX_BOOST_ENTRIES = 100
        internal const val UNRELIABLE_MIN_FAILURES = 3
        internal const val STATS_TTL_MS = 21L * 24 * 60 * 60_000L
        internal const val UNRELIABLE_TTL_MS = 24L * 60 * 60_000L
        internal const val REBUFFER_LIMIT = 2
        internal const val REBUFFER_WINDOW_MS = 10 * 60_000L
        internal const val BOOST_TTL_MS = 3L * 24 * 60 * 60_000L

        /** Remembers only in memory (tests, code paths without a context). */
        fun inMemory(
            elapsedClock: () -> Long = SystemClock::elapsedRealtime,
            wallClock: () -> Long = System::currentTimeMillis,
        ): StreamHealthStore = StreamHealthStore({ null }, elapsedClock, wallClock)
    }
}
