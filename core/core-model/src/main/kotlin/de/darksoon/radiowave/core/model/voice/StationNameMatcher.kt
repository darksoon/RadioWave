// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.voice

import de.darksoon.radiowave.core.model.voice.StationNameNormalizer.Analyzed
import kotlin.math.max

/**
 * How well a spoken query names a station, from 0.0 (unrelated) to 1.0 (same name).
 *
 * Rough scale:
 *  - 1.0  same name after normalisation ("eins live" = "1LIVE")
 *  - 0.97 same name once filler words are ignored ("Radio Bob" = "BOB")
 *  - 0.80–0.95 the name starts with the query ("Antenne" → "Antenne Bayern"), or every
 *    query word appears in the name
 *  - 0.70–0.85 the query appears inside the name, or a small typo ("Antene Bayern")
 *  - below 0.6 only loosely related
 *
 * Numbers must agree for a typo match: "WDR 2" never fuzzily becomes "WDR 4", "Bayern 1"
 * never "Bayern 3".
 */
object StationNameMatcher {

    const val EXACT = 1.0
    const val EXACT_WITHOUT_FILLER = 0.97

    fun score(query: String, name: String): Double =
        score(StationNameNormalizer.analyze(query), StationNameNormalizer.analyze(name))

    fun score(query: Analyzed, name: Analyzed): Double {
        if (query.compact.isEmpty() || name.compact.isEmpty()) return 0.0
        if (query.compact == name.compact) return EXACT
        if (query.core.isNotEmpty() && query.core == name.core) return EXACT_WITHOUT_FILLER

        // "Radio Hamburg" is a brand of its own: when the query says a filler word the name
        // lacks, comparisons without the filler words count less ("Hamburg Zwei" is no close
        // match any more, "Fritz vom rbb" for "Radio Fritz" still a directory candidate).
        val fillersInName = query.fillerTokens.all { it in name.tokens }
        val corePenalty = if (fillersInName) 0.0 else FILLER_MISMATCH_PENALTY

        var best = max(
            prefixOrContainsScore(query.compact, name.compact),
            typoScore(query.compact, name.compact),
        )
        if (query.core.isNotEmpty() && name.core.isNotEmpty()) {
            val coreScore = max(prefixOrContainsScore(query.core, name.core), typoScore(query.core, name.core))
            best = max(best, coreScore - corePenalty)
        }
        best = max(best, tokenCoverageScore(query, name) - corePenalty)
        return best.coerceIn(0.0, EXACT_WITHOUT_FILLER - 0.01)
    }

    private fun prefixOrContainsScore(q: String, n: String): Double {
        if (q.length < MIN_PARTIAL_LENGTH) return 0.0
        val digitsAgree = digitsAgree(q, n)
        return when {
            // "antenne" → "antennebayern"
            n.startsWith(q) && (digitsAgree || !q.last().isDigit()) ->
                0.80 + 0.15 * q.length / n.length
            // "bayern3" → "antennebayern3"? Only as a weak hint.
            n.contains(q) && (digitsAgree || !q.last().isDigit()) ->
                0.70 + 0.15 * q.length / n.length
            // The query says more than the name ("antenne bayern hits" for "Antenne Bayern").
            n.length >= MIN_PARTIAL_LENGTH && q.startsWith(n) && digitsAgree ->
                0.65 + 0.15 * n.length / q.length
            else -> 0.0
        }
    }

    /** Small spelling slips on the whole name; never when the numbers differ. */
    private fun typoScore(q: String, n: String): Double {
        if (!digitsAgree(q, n)) return 0.0
        val longer = max(q.length, n.length)
        if (longer < 4) return 0.0
        val distance = StationNameNormalizer.editDistance(q, n)
        if (distance > allowedTypos(longer)) return 0.0
        val similarity = 1.0 - distance.toDouble() / longer
        return 0.95 * similarity
    }

    /** Every word of the query appears (or almost appears) in the name, in any order. */
    private fun tokenCoverageScore(query: Analyzed, name: Analyzed): Double {
        val queryTokens = query.coreTokens.ifEmpty { query.tokens }
        val nameTokens = name.tokens
        if (queryTokens.isEmpty() || nameTokens.isEmpty()) return 0.0
        val matched = queryTokens.count { token -> nameTokens.any { tokenMatches(token, it) } }
        if (matched < queryTokens.size) {
            return 0.5 * matched / queryTokens.size
        }
        // A bare number ("Radio Eins" without its filler word) must not pick "1LIVE".
        if (queryTokens.all { token -> token.all { it.isDigit() } }) return 0.5
        val nameCoreSize = name.coreTokens.size.coerceAtLeast(1)
        val precision = (queryTokens.size.toDouble() / nameCoreSize).coerceAtMost(1.0)
        return 0.78 + 0.12 * precision
    }

    private fun tokenMatches(queryToken: String, nameToken: String): Boolean {
        if (queryToken == nameToken) return true
        if (queryToken.any { it.isDigit() } || nameToken.any { it.isDigit() }) return false
        val longer = max(queryToken.length, nameToken.length)
        if (longer < 4) return false
        return StationNameNormalizer.editDistance(queryToken, nameToken) <= allowedTypos(longer)
    }

    private fun allowedTypos(length: Int): Int = when {
        length >= 10 -> 2
        length >= 4 -> 1
        else -> 0
    }

    private fun digitsAgree(a: String, b: String): Boolean = digitsOf(a) == digitsOf(b)

    private fun digitsOf(value: String): String = value.filter { it.isDigit() }

    private const val MIN_PARTIAL_LENGTH = 3
    private const val FILLER_MISMATCH_PENALTY = 0.15
}
