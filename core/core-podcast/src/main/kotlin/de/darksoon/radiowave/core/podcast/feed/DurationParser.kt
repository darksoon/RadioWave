// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

/**
 * Parses `itunes:duration`. Feeds use plain seconds ("3600", "3600.5") or clock notation
 * ("1:02:03", "62:03", "01:02:03.250"); a few write "1h 2m 3s". Returns milliseconds, or
 * null for anything unusable (empty, negative, garbage, absurdly long).
 */
object DurationParser {

    private const val MAX_DURATION_MS = 100L * 60 * 60 * 1000 // 100 h: anything above is broken
    private val unitPattern = Regex("""^(?:(\d+)\s*h)?\s*(?:(\d+)\s*m(?:in)?)?\s*(?:(\d+)\s*s(?:ec)?)?$""", RegexOption.IGNORE_CASE)

    fun parseMillis(raw: String?): Long? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val millis = when {
            text.contains(':') -> parseClock(text)
            text.any { it.isLetter() } -> parseUnits(text)
            else -> parseSeconds(text)
        } ?: return null
        return millis.takeIf { it in 1..MAX_DURATION_MS }
    }

    private fun parseSeconds(text: String): Long? {
        val seconds = text.replace(',', '.').toDoubleOrNull() ?: return null
        if (seconds.isNaN() || seconds < 0) return null
        return (seconds * 1000).toLong()
    }

    private fun parseClock(text: String): Long? {
        val parts = text.split(':')
        if (parts.size !in 2..3 || parts.any { it.isBlank() }) return null
        val seconds = parts.last().replace(',', '.').toDoubleOrNull() ?: return null
        val wholeParts = parts.dropLast(1).map { it.trim().toLongOrNull() ?: return null }
        if (seconds < 0 || wholeParts.any { it < 0 }) return null
        val (hours, minutes) = if (wholeParts.size == 2) wholeParts[0] to wholeParts[1] else 0L to wholeParts[0]
        return hours * 3_600_000 + minutes * 60_000 + (seconds * 1000).toLong()
    }

    private fun parseUnits(text: String): Long? {
        val match = unitPattern.matchEntire(text) ?: return null
        val (h, m, s) = match.destructured
        if (h.isEmpty() && m.isEmpty() && s.isEmpty()) return null
        return (h.toLongOrNull() ?: 0) * 3_600_000 + (m.toLongOrNull() ?: 0) * 60_000 + (s.toLongOrNull() ?: 0) * 1000
    }
}
