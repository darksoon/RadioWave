// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import de.darksoon.radiowave.core.model.voice.StationNameNormalizer
import java.text.Normalizer
import java.util.Locale
import kotlin.math.log10

/** A suggestion and the source's tags it shares (as written at the source; may be empty). */
data class SimilarStation(
    val station: Station,
    val sharedTags: List<String> = emptyList(),
)

/** Outcome of a "similar stations" lookup. */
sealed interface SimilarStationsResult {
    /**
     * [matchedTags]: the source's tags behind the picks. Empty when nothing shared a tag and
     * the picks only come from [matchedCountry].
     */
    data class Found(
        val items: List<SimilarStation>,
        val matchedTags: List<String> = emptyList(),
        val matchedCountry: String? = null,
        val matchedCountryCode: String? = null,
    ) : SimilarStationsResult

    /** The directory answered, but nothing fits. */
    data object NoMatch : SimilarStationsResult

    /** The station has neither telling tags nor a country (typically an own station). */
    data object NotEnoughInfo : SimilarStationsResult

    /** The directory could not be reached. */
    data object Unavailable : SimilarStationsResult
}

/**
 * Ranking of stations similar to a given one, from Radio Browser data only.
 *
 * Shared tags decide: one more tag in common always outweighs all bonuses together (language,
 * country, popularity, few unrelated tags); a related tag ("jazz" – "smooth jazz") counts half.
 * Tags that say nothing about the programme ("radio",
 * "music", "fm", frequencies, the station's own country or language) never count, and very
 * common ones ("pop", "news") count half as much as specific ones ("synthwave").
 */
object SimilarStationRanker {
    const val DEFAULT_LIMIT = 20
    const val MAX_QUERY_TAGS = 3

    private const val SPECIFIC_TAG = 16.0
    private const val BROAD_TAG = 8.0

    // All bonuses together (7.5) stay below one broad tag.
    private const val SAME_LANGUAGE = 3.0
    private const val SAME_COUNTRY = 2.0
    private const val MAX_POPULARITY = 1.5
    private const val MAX_FOCUS = 1.0

    /** log10 of the clicks per day at which popularity stops counting further. */
    private const val POPULARITY_CAP_LOG = 4.0

    /** Words without meaning for the programme: "jazz radio" counts as "jazz", "live radio" not at all. */
    private val MEANINGLESS = setOf(
        "radio", "radios", "music", "musik", "musica", "musique", "muzyka", "fm", "am", "ukw", "dab",
        "online", "onlineradio", "webradio", "internetradio", "internet", "web", "www", "live",
        "livestream", "livestreaming", "station", "stations", "radiostation", "sender", "radiosender",
        "stream", "streaming", "broadcast", "broadcasting", "mp3", "aac", "aacplus", "ogg", "opus",
        "flac", "hls", "hd", "hq", "free", "various", "variety", "varied", "misc", "miscellaneous",
        "other", "others", "unknown", "none", "general", "entertainment", "unterhaltung", "local",
        "the", "of", "and", "und", "deutsch", "deutschland", "deutschsprachig",
    )

    private val BROAD = setOf(
        "pop", "rock", "news", "nachrichten", "talk", "hits", "hit",
        "charts", "top40", "topcharts", "dance", "electronic", "oldies", "information", "info", "culture",
        "kultur", "sport", "sports", "public", "community", "commercial", "regional", "christian",
        "adultcontemporary",
    )

    private val NON_WORD = Regex("[^\\p{L}\\p{Nd}]+")
    private val COMBINING_MARKS = Regex("\\p{Mn}+")
    private val FREQUENCY = Regex("[0-9]+([.,][0-9]+)?\\s*(fm|am|mhz|khz|kbps|kbit|k)?")
    private val DECADE = Regex("(?:19|20)?([0-9]0)(?:s|er|ies)")
    private val QUALITY_SUFFIX = Regex(
        "(?i)\\b(?:[0-9]{2,4}\\s*k(?:bps|bit(?:/s)?|b/s)?|mp3|aac|aacp|ogg|opus|flac|hls|hq|lq|hd)(?=$|[^\\p{L}\\p{Nd}])\\+?",
    )

    private class TagKey(val label: String, val words: List<String>) {
        /** "hip-hop", "Hip Hop" and "hiphop" are the same tag. */
        val key: String = words.joinToString("")
        val weight: Double = if (key in BROAD) BROAD_TAG else SPECIFIC_TAG

        /** "smooth jazz" contains "jazz" (whole words only). */
        fun containsWordsOf(other: TagKey): Boolean =
            other.words.size < words.size &&
                words.windowed(other.words.size).any { it == other.words }
    }

    /** The tags of [station] that say something about its programme, in directory order. */
    fun meaningfulTags(station: Station): List<String> = tagKeys(station).map { it.label }

    /** Tags to look up for [station]: at most [MAX_QUERY_TAGS], specific ones first. */
    fun queryTags(station: Station): List<String> =
        tagKeys(station).sortedByDescending { it.weight }.take(MAX_QUERY_TAGS).map { it.label }

    /**
     * Best matches for [source], each sharing at least one telling tag. Leaves out the station
     * itself, its other entries (bitrate, URL) and all but the best entry of every suggestion.
     *
     * [topStationUuids]: stations of the known top list; the local directory has no click
     * counts, so this is its only sign of popularity.
     */
    fun rankByTags(
        source: Station,
        candidates: List<Station>,
        topStationUuids: Set<String> = emptySet(),
        limit: Int = DEFAULT_LIMIT,
    ): List<SimilarStation> {
        val sourceTags = tagKeys(source)
        if (sourceTags.isEmpty()) return emptyList()
        val scored = candidates.mapNotNull { candidate ->
            val candidateTags = tagKeys(candidate)
            var score = 0.0
            val shared = mutableListOf<String>()
            for (tag in sourceTags) {
                val points = matchPoints(tag, candidateTags)
                if (points > 0.0) {
                    score += points
                    shared += tag.label
                }
            }
            if (shared.isEmpty()) return@mapNotNull null
            score += MAX_FOCUS * shared.size.coerceAtMost(candidateTags.size) / candidateTags.size
            score += bonus(source, candidate, topStationUuids)
            Scored(candidate, shared, score)
        }
        return best(source, scored, limit)
    }

    /**
     * Stand-in when no tag helps: stations from the same country, same language and popular
     * ones first.
     */
    fun rankByCountry(
        source: Station,
        candidates: List<Station>,
        topStationUuids: Set<String> = emptySet(),
        limit: Int = DEFAULT_LIMIT,
    ): List<SimilarStation> = best(
        source,
        candidates.filter { sameText(source.countryCode, it.countryCode) }
            .map { Scored(it, emptyList(), bonus(source, it, topStationUuids)) },
        limit,
    )

    private class Scored(val station: Station, val sharedTags: List<String>, val score: Double)

    private fun best(source: Station, scored: List<Scored>, limit: Int): List<SimilarStation> {
        val sourceIdentity = Identity(source)
        val ordered = scored
            .filter { it.station.uuid.isNotBlank() && it.station.name.isNotBlank() && it.station.streamUrl.isNotBlank() }
            .sortedWith(
                compareByDescending<Scored> { it.score }
                    .thenByDescending { it.station.clickCount }
                    .thenByDescending { !it.station.faviconUrl.isNullOrBlank() }
                    .thenBy { it.station.name.lowercase(Locale.ROOT) }
                    .thenBy { it.station.uuid },
            )
        val picked = mutableListOf<Pair<Identity, SimilarStation>>()
        for (entry in ordered) {
            val identity = Identity(entry.station)
            if (identity.isSameStationAs(sourceIdentity)) continue
            val index = picked.indexOfFirst { it.first.isSameStationAs(identity) }
            if (index >= 0) {
                // Another entry of a pick: keep the place, offer the better stream.
                val (known, similar) = picked[index]
                if (entry.station.isPreferredOver(known.station, emptySet())) {
                    picked[index] = identity to similar.copy(station = entry.station)
                }
            } else if (picked.size < limit) {
                picked += identity to SimilarStation(entry.station, entry.sharedTags)
            }
        }
        return picked.map { it.second }
    }

    private fun matchPoints(tag: TagKey, candidateTags: List<TagKey>): Double {
        if (candidateTags.any { it.key == tag.key }) return tag.weight
        val partial = candidateTags
            .filter { it.containsWordsOf(tag) || tag.containsWordsOf(it) }
            .maxOfOrNull { minOf(it.weight, tag.weight) }
            ?: return 0.0
        return partial / 2
    }

    private fun bonus(source: Station, candidate: Station, topStationUuids: Set<String>): Double {
        var score = 0.0
        if (languages(source).any { it in languages(candidate) }) score += SAME_LANGUAGE
        if (sameText(source.countryCode, candidate.countryCode)) score += SAME_COUNTRY
        val clicks = log10(1.0 + candidate.clickCount.coerceAtLeast(0)) / POPULARITY_CAP_LOG
        val popularity = if (candidate.uuid in topStationUuids) 1.0 else clicks.coerceAtMost(1.0)
        return score + MAX_POPULARITY * popularity
    }

    private fun tagKeys(station: Station): List<TagKey> {
        val place = (words(station.country.orEmpty()) + words(station.language.orEmpty()) +
            words(station.countryCode.orEmpty())).toSet()
        return station.tags.mapNotNull { raw ->
            val label = raw.trim()
            val words = words(label).filterNot { it in MEANINGLESS }
            when {
                // "german" on a German station repeats what the language bonus already covers.
                words.all { it in place } -> null
                FREQUENCY.matches(label.lowercase(Locale.ROOT)) -> null
                else -> TagKey(label, words)
            }
        }.distinctBy { it.key }
    }

    private fun words(value: String): List<String> =
        Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .split(NON_WORD)
            .filter { it.isNotEmpty() }
            .map { word -> DECADE.matchEntire(word)?.let { it.groupValues[1] + "s" } ?: word }

    private fun languages(station: Station): Set<String> =
        station.language.orEmpty().split(',', '/', ';')
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toSet()

    private fun sameText(a: String?, b: String?): Boolean =
        !a.isNullOrBlank() && !b.isNullOrBlank() && a.trim().equals(b.trim(), ignoreCase = true)

    /** What makes two directory entries the same station, whatever their bitrate or URL. */
    private class Identity(val station: Station) {
        private val duplicateKey = station.duplicateKey()
        private val streamKey = station.streamUrl.trim().lowercase(Locale.ROOT)
            .substringAfter("://").removePrefix("www.").trimEnd('/', ';')
        private val nameKey = nameKey(station.name)

        fun isSameStationAs(other: Identity): Boolean =
            station.uuid == other.station.uuid ||
                (streamKey.isNotEmpty() && streamKey == other.streamKey) ||
                (duplicateKey != null && duplicateKey == other.duplicateKey) ||
                (nameKey == other.nameKey && countryCompatible(other.station))

        // "Radio One" exists in many countries; without a country the name decides.
        private fun countryCompatible(other: Station): Boolean =
            station.countryCode.isNullOrBlank() || other.countryCode.isNullOrBlank() ||
                sameText(station.countryCode, other.countryCode)

        private fun nameKey(name: String): String {
            val plain = QUALITY_SUFFIX.replace(name, " ").ifBlank { name }
            return StationNameNormalizer.analyze(plain).compact
                // Names in other scripts have no a-z0-9 at all.
                .ifEmpty { words(plain).joinToString("") }
                .ifEmpty { name.trim() }
        }
    }
}
