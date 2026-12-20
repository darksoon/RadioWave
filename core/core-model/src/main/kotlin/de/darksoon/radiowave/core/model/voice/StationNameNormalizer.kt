// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.voice

import java.text.Normalizer
import java.util.Locale

/**
 * Turns station names and spoken queries into comparable forms.
 *
 * Speech recognisers and the Radio Browser directory spell the same station in many ways:
 * "1LIVE", "1 Live", "Eins Live", "einslive"; "SWR3", "SWR 3", "S W R drei"; "Bayern 3",
 * "BAYERN 3 - Live"; "Ö3", "OE3". The analysis below maps all of those to one key:
 *
 *  - lower case, German umlauts spelled out (ä → ae, ß → ss), other diacritics dropped,
 *    "&" read as "und";
 *  - every character that is not a letter or digit separates tokens;
 *  - number words (German and English, 0–12) become digits, also at the start or the end
 *    of a compound ("einslive" → "1 live", "radioeins" → "radio 1");
 *  - [compact] joins all tokens without spaces, so "s w r 3" and "SWR3" are equal;
 *  - [core] additionally drops filler words such as "radio", "fm" or "sender", which people
 *    say or leave out at will ("Radio Bob", "Bob").
 */
object StationNameNormalizer {

    /** Result of [analyze]. */
    data class Analyzed(
        /** All tokens, number words already turned into digits. */
        val tokens: List<String>,
        /** [tokens] without filler words. */
        val coreTokens: List<String>,
    ) {
        val compact: String = tokens.joinToString("")
        val core: String = coreTokens.joinToString("")

        /** The filler words that were said ("radio", "fm", …). */
        val fillerTokens: List<String> get() = tokens.filter { it in FILLER_WORDS }

        /** The digit groups in order, e.g. "104 6 rtl" → "104|6". Used to keep "Bayern 1" apart from "Bayern 3". */
        val digits: String = tokens.flatMap { token -> DIGIT_RUN.findAll(token).map { it.value }.toList() }
            .joinToString("|")
    }

    private val DIGIT_RUN = Regex("[0-9]+")
    private val NON_ALNUM = Regex("[^a-z0-9]+")
    private val COMBINING_MARKS = Regex("\\p{Mn}+")

    /** Number words → digits. Only whole words and compound edges (see [splitCompound]). */
    private val NUMBER_WORDS: Map<String, String> = mapOf(
        "null" to "0", "zero" to "0",
        "eins" to "1", "one" to "1",
        "zwei" to "2", "zwo" to "2", "two" to "2",
        "drei" to "3", "three" to "3",
        "vier" to "4", "four" to "4",
        "fuenf" to "5", "five" to "5",
        "sechs" to "6", "six" to "6",
        "sieben" to "7", "seven" to "7",
        "acht" to "8", "eight" to "8",
        "neun" to "9", "nine" to "9",
        "zehn" to "10", "ten" to "10",
        "elf" to "11", "eleven" to "11",
        "zwoelf" to "12", "twelve" to "12",
    )

    /**
     * Number words that may be glued to a name ("einslive", "radioeins", "bremenvier").
     * Short or ambiguous words ("elf", "one", "ten", "acht") are left out: they occur
     * inside ordinary words ("nacht", "phone", "station") far too often.
     */
    private val COMPOUND_NUMBER_WORDS = listOf(
        "eins", "zwei", "drei", "vier", "fuenf", "sechs", "sieben", "neun", "zehn", "zwoelf",
    )

    /** Words that don't identify a station. Kept in [Analyzed.tokens], dropped from [Analyzed.coreTokens]. */
    private val FILLER_WORDS = setOf(
        "radio", "radiosender", "sender", "station", "fm", "am", "ukw", "webradio", "internetradio",
        "stream", "livestream", "online", "der", "die", "das", "den", "the", "von", "vom", "of",
        "kanal", "channel", "programm", "und", "and",
    )

    /** Lower-cased, umlauts spelled out, diacritics removed, only `[a-z0-9 ]`, single spaces. */
    fun normalize(value: String): String {
        val lowered = value.lowercase(Locale.ROOT)
            .replace("ä", "ae")
            .replace("ö", "oe")
            .replace("ü", "ue")
            .replace("ß", "ss")
            .replace("&", " und ")
            .replace("+", " plus ")
        return Normalizer.normalize(lowered, Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace(NON_ALNUM, " ")
            .trim()
    }

    fun analyze(value: String): Analyzed {
        val tokens = normalize(value)
            .split(' ')
            .filter { it.isNotEmpty() }
            .flatMap(::splitCompound)
            .flatMap(::splitLettersAndDigits)
            .map { NUMBER_WORDS[it] ?: it }
        val coreTokens = tokens.filterNot { it in FILLER_WORDS }
        return Analyzed(tokens = tokens, coreTokens = coreTokens)
    }

    /**
     * "einslive" → [eins, live]; "radioeins" → [radio, eins]. The remaining part must have
     * at least three letters so that words like "dreist" or "neuner" stay whole.
     */
    private fun splitCompound(token: String): List<String> {
        if (token in NUMBER_WORDS) return listOf(token)
        for (word in COMPOUND_NUMBER_WORDS) {
            if (token.length >= word.length + 3 && token.startsWith(word)) {
                val rest = token.substring(word.length)
                if (rest.all { it.isLetter() }) return listOf(word, rest)
            }
            if (token.length >= word.length + 3 && token.endsWith(word)) {
                val rest = token.substring(0, token.length - word.length)
                if (rest.all { it.isLetter() }) return listOf(rest, word)
            }
        }
        return listOf(token)
    }

    /** "swr3" stays one token for [Analyzed.compact], but "1live" → [1, live] matches "eins live" token-wise. */
    private fun splitLettersAndDigits(token: String): List<String> {
        if (token.all { it.isDigit() } || token.none { it.isDigit() }) return listOf(token)
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var currentIsDigit = token.first().isDigit()
        for (char in token) {
            if (char.isDigit() != currentIsDigit) {
                parts += current.toString()
                current.clear()
                currentIsDigit = char.isDigit()
            }
            current.append(char)
        }
        parts += current.toString()
        return parts
    }

    /** Optimal string alignment distance (Damerau-Levenshtein with adjacent swaps). */
    fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val rows = a.length + 1
        val cols = b.length + 1
        val d = Array(rows) { IntArray(cols) }
        for (i in 0 until rows) d[i][0] = i
        for (j in 0 until cols) d[0][j] = j
        for (i in 1 until rows) {
            for (j in 1 until cols) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var best = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = minOf(best, d[i - 2][j - 2] + 1)
                }
                d[i][j] = best
            }
        }
        return d[a.length][b.length]
    }
}
