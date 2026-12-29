// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.search

import java.text.Normalizer

/** The parts of [name] that [query] matches, as index ranges into [name]; empty for a mere typo match. */
fun highlightRanges(query: String, name: String): List<IntRange> {
    val forms = spellings(query)
    if (forms.isEmpty()) return emptyList()
    val index = NameIndex(name)
    // The whole query in one piece, also across a space or dot ("hard base" in "HardBase.FM").
    for (form in forms) {
        index.find(form.compact, atWordStart = true)?.let { return listOf(it) }
    }
    for (form in forms) {
        if (form.compact.length >= 3) index.find(form.compact, atWordStart = false)?.let { return listOf(it) }
    }
    val words = forms.first().tokens.filter { it.length >= 2 }
    if (words.size < 2) return emptyList()
    val ranges = words.mapNotNull { index.find(it, atWordStart = true) }.sortedBy { it.first }
    // Overlapping hits ("rock rockabilly") become one.
    return ranges.fold(emptyList()) { merged, range ->
        val last = merged.lastOrNull()
        if (last != null && range.first <= last.last) {
            merged.dropLast(1) + listOf(last.first..maxOf(last.last, range.last))
        } else {
            merged + listOf(range)
        }
    }
}

/** Letters and digits of a name in two spellings (ö → o, ö → oe), each with its place in the name. */
private class NameIndex(name: String) {
    private class Letters(val text: String, val positions: List<Int>, val wordStarts: Set<Int>)

    private val variants = listOf(letters(name, umlauts = false), letters(name, umlauts = true))

    fun find(needle: String, atWordStart: Boolean): IntRange? {
        for (letters in variants) {
            var at = letters.text.indexOf(needle)
            while (at >= 0) {
                if (!atWordStart || at in letters.wordStarts) {
                    return letters.positions[at]..letters.positions[at + needle.length - 1]
                }
                at = letters.text.indexOf(needle, at + 1)
            }
        }
        return null
    }

    private fun letters(name: String, umlauts: Boolean): Letters {
        val text = StringBuilder()
        val positions = mutableListOf<Int>()
        val wordStarts = mutableSetOf<Int>()
        var newWord = true
        name.forEachIndexed { position, char ->
            val folded = when (val lower = char.lowercaseChar()) {
                'ß' -> "ss"
                'ä' -> if (umlauts) "ae" else "a"
                'ö' -> if (umlauts) "oe" else "o"
                'ü' -> if (umlauts) "ue" else "u"
                else -> Normalizer.normalize(lower.toString(), Normalizer.Form.NFD).filter { it.isLetterOrDigit() }
            }
            if (folded.isEmpty()) {
                if (Character.getType(char) != Character.NON_SPACING_MARK.toInt()) newWord = true
            } else {
                if (newWord) wordStarts += text.length
                newWord = false
                text.append(folded)
                repeat(folded.length) { positions += position }
            }
        }
        return Letters(text.toString(), positions, wordStarts)
    }
}
