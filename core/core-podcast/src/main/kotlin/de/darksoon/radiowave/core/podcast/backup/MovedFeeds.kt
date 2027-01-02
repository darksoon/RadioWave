// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.backup

/**
 * Recognises a podcast whose feed has a new address. Another device only sees that one address is
 * gone and another one is new; taken for unfollowing and following, that would cost the downloads
 * and the progress the others don't know yet.
 */
object MovedFeeds {
    class Feed(
        val url: String,
        val title: String,
        val artworkUrl: String?,
        val websiteUrl: String?,
        val guids: Set<String>,
        val audioUrls: Set<String>,
    )

    /** Old address to new one, each used once. */
    fun find(gone: List<Feed>, new: List<Feed>): Map<String, String> {
        if (gone.isEmpty() || new.isEmpty()) return emptyMap()
        val pairs = gone.flatMap { old -> new.map { Triple(old.url, it.url, inCommon(old, it)) } }
            .filter { it.third > 0 }
            .sortedWith(compareByDescending<Triple<String, String, Int>> { it.third }.thenBy { it.first }.thenBy { it.second })
        val moved = LinkedHashMap<String, String>()
        val taken = HashSet<String>()
        for ((from, to) in pairs) if (from !in moved && taken.add(to)) moved[from] = to
        return moved
    }

    /**
     * How sure it is that both are the same podcast, 0 for not enough. Shows of one publisher often
     * share the website, the artwork or a bonus episode, so it takes the title and something else,
     * or for a renamed one the artwork and an episode.
     */
    private fun inCommon(a: Feed, b: Feed): Int {
        val title = a.title.isNotBlank() && a.title.trim().equals(b.title.trim(), ignoreCase = true)
        val artwork = a.artworkUrl != null && a.artworkUrl == b.artworkUrl
        val website = a.websiteUrl != null && a.websiteUrl == b.websiteUrl
        val guid = a.guids.any { it in b.guids }
        val audio = a.audioUrls.any { it in b.audioUrls }
        val count = listOf(title, artwork, website, guid, audio).count { it }
        return if (title && count >= 2 || artwork && guid && audio) count else 0
    }
}
