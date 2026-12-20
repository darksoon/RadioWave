// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

/**
 * Feed text is untrusted and often HTML. The app never renders it as HTML: tags are dropped,
 * common entities decoded, whitespace collapsed and the length capped.
 */
internal object TextSanitizer {

    private const val MAX_INPUT_CHARS = 64_000

    private val blockTags = Regex("""(?i)<\s*(br|/p|/div|/li|/h\d)\b[^>]*>""")
    private val tags = Regex("""<[^>]*>""")
    private val scriptOrStyle = Regex("""(?is)<\s*(script|style)\b.*?</\s*\1\s*>""")
    private val numericEntity = Regex("""&#(x?)([0-9a-fA-F]+);""")
    private val namedEntities = mapOf(
        "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&apos;" to "'",
        "&#39;" to "'", "&nbsp;" to " ", "&ndash;" to "–", "&mdash;" to "—", "&hellip;" to "…",
        "&laquo;" to "«", "&raquo;" to "»", "&bdquo;" to "„", "&ldquo;" to "“", "&rdquo;" to "”",
        "&lsquo;" to "‘", "&rsquo;" to "’", "&auml;" to "ä", "&ouml;" to "ö", "&uuml;" to "ü",
        "&Auml;" to "Ä", "&Ouml;" to "Ö", "&Uuml;" to "Ü", "&szlig;" to "ß", "&euro;" to "€",
        // Last, so "&amp;lt;" becomes "&lt;" and not "<".
        "&amp;" to "&",
    )

    fun plainText(raw: String?, maxLength: Int = 4_000): String? {
        if (raw.isNullOrBlank()) return null
        // Bound the regex work on hostile input before anything else runs.
        var text = scriptOrStyle.replace(raw.take(MAX_INPUT_CHARS), " ")
        text = blockTags.replace(text, "\n")
        text = tags.replace(text, "")
        text = decodeEntities(text)
        text = text.lines()
            .map { it.replace(Regex("""[ \t\u00A0]+"""), " ").trim() }
            .joinToString("\n")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
        if (text.isEmpty()) return null
        return if (text.length > maxLength) text.take(maxLength).trimEnd() + "…" else text
    }

    fun singleLine(raw: String?, maxLength: Int = 300): String? =
        plainText(raw, maxLength)?.replace('\n', ' ')?.replace(Regex(""" {2,}"""), " ")

    private fun decodeEntities(input: String): String {
        var text = numericEntity.replace(input) { m ->
            val code = m.groupValues[2].toIntOrNull(if (m.groupValues[1].isEmpty()) 10 else 16)
            if (code == null || code !in 1..0x10FFFF || code in 0xD800..0xDFFF) "" else String(Character.toChars(code))
        }
        namedEntities.forEach { (entity, value) -> text = text.replace(entity, value) }
        return text
    }
}
