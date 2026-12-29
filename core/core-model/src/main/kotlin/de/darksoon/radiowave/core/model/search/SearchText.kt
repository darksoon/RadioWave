// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.search

import de.darksoon.radiowave.core.model.voice.StationNameNormalizer
import java.text.Normalizer
import java.util.Locale

/**
 * One comparable spelling of a text: words separated by single spaces.
 * [fromNumberWords] marks the spelling in which "eins" became "1".
 */
internal class Spelling(val words: String, val fromNumberWords: Boolean = false) {
    val tokens: List<String> = words.split(' ').filter { it.isNotEmpty() }
    val compact: String = tokens.joinToString("")
}

/**
 * The spellings a text can be typed in: accents dropped ("osterreich", all scripts), German
 * umlauts spelled out ("oesterreich") and number words as digits ("eins live" = "1 live").
 */
internal fun spellings(text: String): List<Spelling> {
    val spelledOut = StationNameNormalizer.normalize(text)
    val digits = StationNameNormalizer.analyze(text).tokens.joinToString(" ")
    return listOf(
        Spelling(foldAccents(text)),
        Spelling(spelledOut),
        Spelling(digits, fromNumberWords = digits.replace(" ", "") != spelledOut.replace(" ", "")),
    )
        .filter { it.compact.isNotEmpty() }
        .distinctBy { it.words }
}

/** Lower case without accents; letters of every script stay, everything else separates words. */
internal fun foldAccents(text: String): String {
    val out = StringBuilder(text.length)
    for (char in Normalizer.normalize(text.lowercase(Locale.ROOT).replace("ß", "ss"), Normalizer.Form.NFD)) {
        when {
            char.isLetterOrDigit() -> out.append(char)
            Character.getType(char) == Character.NON_SPACING_MARK.toInt() -> Unit
            out.isNotEmpty() && out.last() != ' ' -> out.append(' ')
        }
    }
    return out.toString().trim()
}
