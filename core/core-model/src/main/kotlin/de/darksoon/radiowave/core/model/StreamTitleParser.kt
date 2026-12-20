// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

/**
 * Splits an ICY StreamTitle into artist and title at the first separator surrounded by
 * whitespace: " - ", " – ", " — ", " | ", " / " or " ~ ". A colon is deliberately not a
 * separator ("Song: Live at Wembley" would lose its title). Without a separator the whole
 * text is the title and there is no artist.
 */
object StreamTitleParser {

    data class Parts(val artist: String?, val title: String)

    /** Null when [raw] is blank. */
    fun split(raw: String): Parts? {
        val text = raw.trim().takeIf { it.isNotEmpty() } ?: return null
        val parts = SEPARATOR.split(text, limit = 2)
        if (parts.size < 2) return Parts(artist = null, title = text)
        val artist = parts[0].trim().takeIf { it.isNotEmpty() }
        val title = parts[1].trim()
        // "Artist - " or " - Title": keep what is there instead of losing the whole line.
        if (title.isEmpty()) return Parts(artist = null, title = artist ?: text)
        return Parts(artist = artist, title = title)
    }

    fun hasSeparator(text: String): Boolean = SEPARATOR.containsMatchIn(text)

    private val SEPARATOR = Regex("\\s[-–—|/~]\\s")
}
