// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.chapters

import de.darksoon.radiowave.core.podcast.feed.RssParser
import de.darksoon.radiowave.core.podcast.feed.TextSanitizer
import de.darksoon.radiowave.core.podcast.model.Chapter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** A chapter as read from the feed or a chapters file, before [ChapterParser.normalize]. */
data class RawChapter(val startMs: Long, val title: String?, val url: String?)

/**
 * Chapter marks from untrusted sources:
 *  - Podlove Simple Chapters (`<psc:chapter start="00:01:02.500" title="…" href="…"/>` in the
 *    feed item), start times in "normal play time",
 *  - Podcasting 2.0 JSON chapters (`{"chapters":[{"startTime":62.5,"title":"…"}]}`), loaded
 *    from the `podcast:chapters` link.
 *
 * Everything is normalised the same way: sorted by start, one chapter per start time, at most
 * [MAX_CHAPTERS], titles as plain single-line text, links only http(s). Broken input yields an
 * empty list instead of an exception.
 */
object ChapterParser {

    const val MAX_CHAPTERS = 500
    private const val MAX_START_MS = 100L * 60 * 60 * 1000 // 100 h, like DurationParser
    private const val MAX_TITLE_LENGTH = 200

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * Parses a normal-play-time value: `ss`, `ss.mmm`, `mm:ss`, `hh:mm:ss(.mmm)`. Returns
     * milliseconds or null for anything else (negative, garbage, minutes/seconds above 59 in
     * clock notation).
     */
    fun parseNpt(raw: String?): Long? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parts = text.split(':')
        if (parts.size > 3 || parts.any { it.isBlank() }) return null
        val secondsText = parts.last().trim().replace(',', '.')
        if (!secondsText.matches(SECONDS_PATTERN)) return null
        val seconds = secondsText.toDoubleOrNull() ?: return null
        val whole = parts.dropLast(1).map { part ->
            part.trim().takeIf { it.all(Char::isDigit) }?.toLongOrNull() ?: return null
        }
        if (whole.isNotEmpty() && seconds >= 60.0) return null
        val (hours, minutes) = when (whole.size) {
            0 -> 0L to 0L
            1 -> 0L to whole[0]
            else -> whole[0] to whole[1]
        }
        if (whole.size == 2 && minutes >= 60) return null
        val millis = hours * 3_600_000 + minutes * 60_000 + Math.round(seconds * 1000)
        return millis.takeIf { it in 0..MAX_START_MS }
    }

    /**
     * Parses a Podcasting 2.0 chapters file. Chapters marked `"toc": false` are meant for
     * artwork changes only and are left out of the list.
     */
    fun parseJson(bytes: ByteArray, baseUrl: String?): List<Chapter> {
        val root = try {
            json.parseToJsonElement(bytes.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            return emptyList()
        } catch (e: StackOverflowError) {
            // Absurdly nested input.
            return emptyList()
        }
        val list = ((root as? JsonObject)?.get("chapters") as? JsonArray) ?: return emptyList()
        val raw = list.asSequence()
            .take(MAX_CHAPTERS * 4)
            .mapNotNull { it as? JsonObject }
            .filter { (it["toc"] as? JsonPrimitive)?.booleanOrNull != false }
            .mapNotNull { item ->
                val start = item["startTime"].number() ?: return@mapNotNull null
                if (start.isNaN() || start.isInfinite() || start < 0) return@mapNotNull null
                RawChapter(
                    startMs = Math.round(start * 1000),
                    title = item["title"].text(),
                    url = item["url"].text(),
                )
            }
            .toList()
        return normalize(raw, baseUrl)
    }

    fun normalize(raw: List<RawChapter>, baseUrl: String?): List<Chapter> =
        raw.asSequence()
            .filter { it.startMs in 0..MAX_START_MS }
            .sortedBy { it.startMs }
            .distinctBy { it.startMs }
            .take(MAX_CHAPTERS)
            .map { chapter ->
                Chapter(
                    startMs = chapter.startMs,
                    title = TextSanitizer.singleLine(chapter.title, maxLength = MAX_TITLE_LENGTH).orEmpty(),
                    url = RssParser.resolveUrl(chapter.url, baseUrl),
                )
            }
            .toList()

    /** Index of the chapter playing at [positionMs], or -1 before the first one. */
    /**
     * Drops chapters that start at or after the end of the episode (feeds with marks of a
     * longer, uncut recording). An unknown duration keeps everything.
     */
    fun withinDuration(chapters: List<Chapter>, durationMs: Long?): List<Chapter> {
        val duration = durationMs?.takeIf { it > 0L } ?: return chapters
        return chapters.filter { it.startMs < duration }
    }

    fun indexAt(chapters: List<Chapter>, positionMs: Long): Int {
        var index = -1
        for (i in chapters.indices) {
            if (chapters[i].startMs <= positionMs) index = i else break
        }
        return index
    }

    private fun JsonElement?.number(): Double? {
        val primitive = this as? JsonPrimitive ?: return null
        return primitive.doubleOrNull ?: primitive.contentOrNull?.let(::parseNptSeconds)
    }

    /** Some generators write the start as a string ("62.5" or "00:01:02"). */
    private fun parseNptSeconds(text: String): Double? = parseNpt(text)?.let { it / 1000.0 }

    private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private val SECONDS_PATTERN = Regex("""\d+(\.\d+)?""")
}
