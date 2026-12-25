// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.search

import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.voice.StationNameMatcher
import de.darksoon.radiowave.core.model.voice.StationNameNormalizer
import de.darksoon.radiowave.core.model.voice.VoiceStationRanker
import de.darksoon.radiowave.core.model.voice.VoiceStationRanker.UserContext

/**
 * Order of the typed station search. Pure: the caller loads the stations.
 *
 * How well the name fits always decides first ([Tier]); popularity, country, language and
 * recently played stations only order stations within the same tier.
 */
object StationSearchRanker {

    /** Best first. */
    enum class Tier {
        /** Same name, ignoring case, accents, spaces and quality suffixes. */
        EXACT,

        /** Same name without filler words: "hardbase" = "HardBase.FM". */
        EXACT_WITHOUT_FILLER,
        NAME_START,
        WORD_START,
        CONTAINS,

        /** The query is a genre or country the station belongs to; also the tier without a query. */
        CATEGORY,

        /** Typo. Only listed when nothing fits better. */
        SIMILAR,
    }

    data class Match(val station: Station, val tier: Tier, val typos: Int = 0)

    /**
     * The stations of [stations] that fit [query], best first. A blank query keeps all of
     * them, ordered by popularity and the user's country and language. [popularIds] are
     * stations known to be popular although their own click count is missing (stored ones).
     * [checkCancelled] is called for every station and may throw.
     */
    fun rank(
        query: String,
        stations: List<Station>,
        category: SearchCategory? = null,
        user: UserContext = UserContext.NONE,
        recentIds: Set<String> = emptySet(),
        popularIds: Set<String> = emptySet(),
        checkCancelled: () -> Unit = {},
    ): List<Match> {
        val prepared = PreparedQuery(query)
        val matches = stations
            .distinctBy { it.uuid }
            .mapNotNull {
                checkCancelled()
                prepared.match(it, category)
            }
        val fitting = matches.filter { it.tier != Tier.SIMILAR }
        return fitting.ifEmpty { matches }
            .map { it to relevance(it.station, user, recentIds, popularIds) }
            .sortedWith(
                compareBy<Pair<Match, Double>> { it.first.tier }
                    .thenBy { it.first.typos }
                    .thenByDescending { it.second }
                    .thenBy { it.first.station.name.lowercase() }
                    .thenBy { it.first.station.uuid },
            )
            .map { it.first }
    }

    private fun relevance(
        station: Station,
        user: UserContext,
        recentIds: Set<String>,
        popularIds: Set<String>,
    ): Double =
        0.6 * maxOf(VoiceStationRanker.popularity(station), if (station.uuid in popularIds) TOP_POPULARITY else 0.0) +
            0.2 * VoiceStationRanker.countryMatch(station, user) +
            0.1 * VoiceStationRanker.languageMatch(station, user) +
            if (station.uuid in recentIds) 0.1 else 0.0

    private class PreparedQuery(query: String) {
        private val raw = query.trim()
        private val forms = spellings(raw)
        private val analyzed = StationNameNormalizer.analyze(raw)

        fun match(station: Station, category: SearchCategory?): Match? {
            if (raw.isEmpty()) return Match(station, Tier.CATEGORY)
            nameTier(station.name)?.let { return Match(station, it) }
            if (category != null && category.matches(station)) return Match(station, Tier.CATEGORY)
            return typos(station.name)?.let { Match(station, Tier.SIMILAR, it) }
        }

        private fun nameTier(name: String): Tier? {
            // Only symbols ("!"): nothing to normalize, compare as typed.
            if (forms.isEmpty()) return if (name.contains(raw, ignoreCase = true)) Tier.CONTAINS else null

            val baseName = stationBaseName(name)
            val names = (spellings(baseName) + spellings(name)).distinctBy { it.words }
            if (any(names) { q, n -> q.compact == n.compact }) return Tier.EXACT
            if (analyzed.core.isNotEmpty() && analyzed.core == StationNameNormalizer.analyze(baseName).core) {
                return Tier.EXACT_WITHOUT_FILLER
            }
            if (any(names) { q, n -> startsAt(q, n, 0) }) return Tier.NAME_START
            if (any(names) { q, n -> n.tokens.indices.any { it > 0 && startsAt(q, n, it) } }) return Tier.WORD_START
            return if (any(names, ::contains)) Tier.CONTAINS else null
        }

        private inline fun any(names: List<Spelling>, test: (Spelling, Spelling) -> Boolean): Boolean =
            forms.any { q -> names.any { n -> test(q, n) } }

        /** [q] begins at word [index] of [n]; spaces don't matter ("hard base" = "HardBase"). */
        private fun startsAt(q: Spelling, n: Spelling, index: Int): Boolean {
            val rest = n.tokens.subList(index, n.tokens.size).joinToString("")
            if (!rest.startsWith(q.compact)) return false
            // "eins" is the station 1, not the beginning of "100 Hits".
            val next = rest.getOrNull(q.compact.length)
            return !(q.fromNumberWords && q.compact.last().isDigit() && next?.isDigit() == true)
        }

        private fun contains(q: Spelling, n: Spelling): Boolean {
            if (q.fromNumberWords && q.compact.all { it.isDigit() }) return false
            return n.words.contains(q.words) ||
                (q.compact.length >= MIN_JOINED_LENGTH && n.compact.contains(q.compact)) ||
                (q.tokens.size > 1 && q.tokens.all { word -> n.tokens.any { it.startsWith(word) } })
        }

        /** Number of slips that turn the query into the name or one of its words; null = unrelated. */
        private fun typos(name: String): Int? {
            var best: Int? = null
            val names = spellings(stationBaseName(name))
            for (q in forms) {
                val length = q.compact.length
                if (length < MIN_TYPO_LENGTH) continue
                val allowed = if (length >= 8) 2 else 1
                for (n in names) {
                    for (candidate in candidates(n, length, allowed)) {
                        if (digits(candidate) != digits(q.compact)) continue
                        val distance = StationNameNormalizer.editDistance(q.compact, candidate)
                        if (distance <= allowed && distance < (best ?: Int.MAX_VALUE)) best = distance
                    }
                }
            }
            if (best != null) return best
            val score = StationNameMatcher.score(analyzed, StationNameNormalizer.analyze(stationBaseName(name)))
            return if (analyzed.core.length >= MIN_TYPO_LENGTH && score >= MIN_SIMILARITY) LOOSE_TYPOS else null
        }

        private fun candidates(n: Spelling, length: Int, allowed: Int): Set<String> = buildSet {
            fun addIfClose(value: String) {
                if (value.length in length - allowed..length + allowed) add(value)
            }
            addIfClose(n.compact)
            n.tokens.forEach(::addIfClose)
            // The query may still be incomplete ("harbas"); short ones would fit everything.
            if (length >= MIN_TYPO_PREFIX_LENGTH) {
                for (index in n.tokens.indices) {
                    val rest = n.tokens.subList(index, n.tokens.size).joinToString("")
                    for (size in length - allowed..length + allowed) {
                        if (rest.length > size) add(rest.substring(0, size))
                    }
                }
            }
        }

        private fun digits(value: String) = value.filter { it.isDigit() }
    }

    private const val MIN_JOINED_LENGTH = 4
    private const val MIN_TYPO_LENGTH = 4
    private const val MIN_TYPO_PREFIX_LENGTH = 6
    private const val MIN_SIMILARITY = 0.75
    private const val LOOSE_TYPOS = 3

    /** About 1,000 clicks a day, the lower end of the directory's top list. */
    private const val TOP_POPULARITY = 0.6
}
