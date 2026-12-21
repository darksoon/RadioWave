// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

/**
 * Reads song and artist from the title of a Pixel "Now Playing" notification.
 *
 * The phone builds that title from one localized format with two arguments, title first
 * (`%1$s`) and artist second (`%2$s`), e.g. "%1$s by %2$s" in English, "„%1$s“ von %2$s" in
 * German, "%2$s – %1$s" in Polish or "%2$s의 %1$s" in Korean. Some languages put the artist
 * first, so a dash cannot be read without knowing the format.
 *
 * Preferred path: [parse] with the format string the Now Playing app ships (read from its
 * resources on the device), turned into a pattern. Without it (or when it does not match,
 * e.g. after an app update) a small set of known wordings is tried; anything else is
 * rejected rather than guessed.
 */
object NowPlayingTitleParser {

    data class Song(val title: String, val artist: String)

    /** Longer values are not a song title (and are not kept). */
    const val MAX_FIELD_LENGTH = 200

    /** Longer notification titles (or formats) are rejected before any matching. */
    const val MAX_TEXT_LENGTH = 2 * MAX_FIELD_LENGTH + 100

    /**
     * @param text the notification title (`Notification.EXTRA_TITLE`). The notification text
     *   ("Tap to see your song history") is never passed in.
     * @param format the app's localized format with `%1$s` = title, `%2$s` = artist, if known.
     */
    fun parse(text: String?, format: String? = null): Song? {
        // Checked before any pattern runs: an overlong text is no song line.
        if (text == null || text.length > MAX_TEXT_LENGTH) return null
        if (format != null && format.length > MAX_TEXT_LENGTH) return parse(text, null)
        val clean = stripInvisible(text).trim().takeIf { it.isNotEmpty() } ?: return null
        if (format != null) {
            parseWithFormat(clean, format)?.let { return it }
        }
        return parseQuoted(clean) ?: parseWithConnector(clean)
    }

    /** Applies a `%1$s`/`%2$s` format; null when the text does not fit it. */
    fun parseWithFormat(text: String, format: String): Song? {
        val template = stripInvisible(format).trim()
        val titleAt = template.indexOf(TITLE_ARG)
        val artistAt = template.indexOf(ARTIST_ARG)
        if (titleAt < 0 || artistAt < 0) return null
        val titleFirst = titleAt < artistAt
        val first = if (titleFirst) titleAt else artistAt
        val second = if (titleFirst) artistAt else titleAt
        val prefix = template.substring(0, first)
        val middle = template.substring(first + TITLE_ARG.length, second)
        val suffix = template.substring(second + ARTIST_ARG.length)
        // A song title may contain the connector ("Stand by Me by Ben E. King"); artist names
        // rarely do. So the title takes as much as possible, the artist as little as needed.
        val titleGroup = "(?<title>.+)"
        val artistGroup = "(?<artist>.+?)"
        val pattern = buildString {
            append('^')
            append(literal(prefix))
            append(if (titleFirst) titleGroup else artistGroup)
            append(literal(middle))
            append(if (titleFirst) artistGroup else titleGroup)
            append(literal(suffix))
            append('$')
        }
        // Quotes are compared loosely („“ vs. "" vs. «»): versions and keyboards differ.
        // The replacement is one char for one char, so match positions fit the original.
        val match = Regex(pattern, RegexOption.DOT_MATCHES_ALL).find(normalizeQuotes(text)) ?: return null
        val title = match.groups["title"]?.range?.let { text.substring(it.first, it.last + 1) }
        val artist = match.groups["artist"]?.range?.let { text.substring(it.first, it.last + 1) }
        return song(title, artist)
    }

    /** `"Song" by Artist`, `„Song“ von Artist`, `"Song", Artist`, `«Song» de Artist`. */
    private fun parseQuoted(text: String): Song? {
        val normalized = normalizeQuotes(text)
        if (!normalized.startsWith('"')) return null
        val close = normalized.lastIndexOf('"')
        if (close <= 1) return null
        val title = text.substring(1, close)
        var rest = text.substring(close + 1).trim().trimStart(',', ':', ';').trim()
        val firstSpace = rest.indexOf(' ')
        if (firstSpace > 0) {
            val word = rest.substring(0, firstSpace)
            // "„Song“ von Artist" or a label like "\"Song\", performer: Artist".
            if (word.lowercase() in CONNECTOR_WORDS || word.endsWith(':')) rest = rest.substring(firstSpace + 1)
        }
        return song(title, rest)
    }

    /**
     * `Song by Artist`, `Song von Artist`, `Song par Artist` … (title first). The connectors are
     * tried in a fixed order and the last occurrence of the first one found wins, so
     * "Stand by Me by Ben E. King" and "Song by Paco de Lucía" both come out right.
     */
    private fun parseWithConnector(text: String): Song? {
        for (word in CONNECTOR_WORDS) {
            val needle = " $word "
            val index = text.lastIndexOf(needle, ignoreCase = true)
            if (index <= 0) continue
            song(text.substring(0, index), text.substring(index + needle.length))?.let { return it }
        }
        return null
    }

    private fun song(title: String?, artist: String?): Song? {
        val t = title?.trim()?.trimQuotes()?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_FIELD_LENGTH } ?: return null
        val a = artist?.trim()?.trimQuotes()?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_FIELD_LENGTH } ?: return null
        return Song(title = t, artist = a)
    }

    private fun String.trimQuotes(): String {
        val n = normalizeQuotes(this)
        return if (length >= 2 && n.first() == '"' && n.last() == '"') substring(1, length - 1) else this
    }

    /** A fixed part of the format as a pattern; any run of whitespace matches any run. */
    private fun literal(part: String): String =
        normalizeQuotes(part).split(WHITESPACE).joinToString("\\s+") { if (it.isEmpty()) "" else Regex.escape(it) }

    private fun normalizeQuotes(s: String): String = buildString(s.length) {
        for (c in s) append(if (c in QUOTE_CHARS) '"' else c)
    }

    /** Bidi marks/isolates and zero-width chars (the Arabic format starts with U+202B). */
    private fun stripInvisible(s: String): String = s.filterNot { it in INVISIBLE_CHARS }

    private val WHITESPACE = Regex("\\s+")

    private const val TITLE_ARG = "%1\$s"
    private const val ARTIST_ARG = "%2\$s"

    private val QUOTE_CHARS = setOf('"', '„', '“', '”', '‟', '«', '»', '‹', '›', '「', '」', '『', '』', '＂')

    private val INVISIBLE_CHARS = setOf(
        '\u200B', '\u200C', '\u200D', '\u200E', '\u200F', '\u202A', '\u202B', '\u202C',
        '\u202D', '\u202E', '\u2066', '\u2067', '\u2068', '\u2069', '\uFEFF',
    )

    /**
     * Words joining title and artist in the title-first formats of common languages
     * (en, de, fr, es/pt, it, nl, sv/no, da). Only used without the app's own format.
     */
    private val CONNECTOR_WORDS = listOf("by", "von", "par", "de", "di", "van", "av", "af", "por", "door")
}
