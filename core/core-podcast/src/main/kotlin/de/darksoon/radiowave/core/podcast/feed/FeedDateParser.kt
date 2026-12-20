// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * Lenient parser for `pubDate`. RSS demands RFC 822, real feeds send many variants:
 * missing or wrong weekday, 2-digit years, missing seconds, single-digit days, full or
 * German month names, numeric zones with or without colon, US/European zone names, ISO 8601
 * and date-only values. Returns epoch milliseconds or null; never throws.
 */
object FeedDateParser {

    private val rfc822 = Regex(
        """^(?:[A-Za-zÄÖÜäöü]+\.?,?\s+)?(\d{1,2})[\s-]+([A-Za-zÄÖÜäöü]+)\.?[\s-]+(\d{2,4})""" +
            """(?:\s+(\d{1,2}):(\d{2})(?::(\d{2}))?(?:\.\d+)?)?\s*(.*)$""",
    )

    private val months = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "mär" to 3, "mae" to 3, "mrz" to 3, "apr" to 4,
        "may" to 5, "mai" to 5, "jun" to 6, "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10,
        "okt" to 10, "nov" to 11, "dec" to 12, "dez" to 12,
    )

    private val zoneHours = mapOf(
        "gmt" to 0, "ut" to 0, "utc" to 0, "z" to 0, "wet" to 0,
        "est" to -5, "edt" to -4, "cst" to -6, "cdt" to -5, "mst" to -7, "mdt" to -6,
        "pst" to -8, "pdt" to -7, "akst" to -9, "akdt" to -8, "hst" to -10,
        "bst" to 1, "cet" to 1, "mez" to 1, "west" to 1, "cest" to 2, "mesz" to 2, "eet" to 2,
        "eest" to 3, "msk" to 3, "jst" to 9, "aest" to 10, "aedt" to 11, "nzst" to 12, "nzdt" to 13,
    )

    private val numericZone = Regex("""^([+-])(\d{1,2}):?(\d{2})?""")

    fun parseMillis(raw: String?): Long? {
        val text = raw?.trim()?.replace(Regex("""\s+"""), " ")?.takeIf { it.isNotEmpty() } ?: return null
        return parseRfc822(text) ?: parseIso(text)
    }

    private fun parseRfc822(text: String): Long? {
        val match = rfc822.matchEntire(text) ?: return null
        val groups = match.groupValues
        val day = groups[1].toInt()
        val month = months[groups[2].lowercase(Locale.ROOT).take(3)] ?: return null
        var year = groups[3].toInt()
        if (groups[3].length == 2) year += if (year < 70) 2000 else 1900
        if (groups[3].length == 3) return null
        val hour = groups[4].toIntOrNull() ?: 0
        val minute = groups[5].toIntOrNull() ?: 0
        val second = groups[6].toIntOrNull() ?: 0
        val offset = parseZone(groups[7]) ?: ZoneOffset.UTC
        return try {
            val base = LocalDateTime.of(year, month, day, 0, 0)
            // 24:00 and leap seconds occur in the wild; add instead of failing.
            base.plusHours(hour.toLong()).plusMinutes(minute.toLong()).plusSeconds(second.toLong())
                .takeIf { hour <= 24 && minute < 60 && second <= 60 }
                ?.toInstant(offset)?.toEpochMilli()
        } catch (ignored: java.time.DateTimeException) {
            null
        }
    }

    private fun parseZone(raw: String): ZoneOffset? {
        val zone = raw.trim().removePrefix("(").trim()
        if (zone.isEmpty()) return null
        numericZone.find(zone)?.let { m ->
            val sign = if (m.groupValues[1] == "-") -1 else 1
            val hours = m.groupValues[2].toInt()
            val minutes = m.groupValues[3].toIntOrNull() ?: 0
            if (hours > 18 || minutes > 59) return null
            return runCatching { ZoneOffset.ofHoursMinutes(sign * hours, sign * minutes) }.getOrNull()
        }
        val name = zone.takeWhile { it.isLetter() }.lowercase(Locale.ROOT)
        // "GMT+2" / "UTC-05:00"
        val rest = zone.drop(name.length)
        if ((name == "gmt" || name == "utc") && rest.isNotEmpty()) return parseZone(rest)
        return zoneHours[name]?.let { ZoneOffset.ofHours(it) }
    }

    private fun parseIso(text: String): Long? {
        val normalized = text.replace(' ', 'T')
        try {
            return OffsetDateTime.parse(normalized).toInstant().toEpochMilli()
        } catch (ignored: DateTimeParseException) {
        }
        try {
            return LocalDateTime.parse(normalized).toInstant(ZoneOffset.UTC).toEpochMilli()
        } catch (ignored: DateTimeParseException) {
        }
        try {
            return LocalDate.parse(text.take(10)).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
        } catch (ignored: DateTimeParseException) {
        }
        return null
    }
}
