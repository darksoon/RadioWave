// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.data

import de.darksoon.radiowave.core.podcast.feed.RssParser
import java.util.Locale

/** Normalizes what users paste as a feed link. */
object FeedUrls {

    /**
     * Accepts `https://…`, `http://…`, bare hosts (`feeds.example.com/show`) and the podcast
     * URL schemes `feed:`, `itpc:`, `pcast:`, `podcast:`. Returns null when no http(s) URL
     * can be made of it.
     */
    fun normalize(input: String): String? {
        var value = input.trim()
        if (value.isEmpty() || value.any { it.isWhitespace() }) return null
        val lower = value.lowercase(Locale.ROOT)
        val podcastSchemes = listOf("feed://", "itpc://", "pcast://", "podcast://")
        podcastSchemes.firstOrNull { lower.startsWith(it) }?.let { value = "https://" + value.substring(it.length) }
        if (lower.startsWith("feed:http")) value = value.substring("feed:".length)
        if (!value.contains("://")) value = "https://$value"
        return RssParser.resolveUrl(value, null)
    }
}
