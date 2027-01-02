// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.backup

import org.junit.Assert.assertEquals
import org.junit.Test

class MovedFeedsTest {

    private fun feed(
        url: String,
        title: String = "Show",
        artwork: String? = null,
        website: String? = null,
        guid: String? = null,
        audio: String? = null,
    ) = MovedFeeds.Feed(url, title, artwork, website, setOfNotNull(guid), setOfNotNull(audio))

    private fun find(old: MovedFeeds.Feed, vararg new: MovedFeeds.Feed) = MovedFeeds.find(listOf(old), new.toList())

    @Test
    fun `title and one more thing is the same podcast`() {
        val moved = mapOf("old" to "new")
        assertEquals(moved, find(feed("old", website = "w"), feed("new", " show", website = "w")))
        assertEquals(moved, find(feed("old", guid = "g"), feed("new", guid = "g")))
        assertEquals("renamed", moved, find(feed("old", "A", "i", null, "g", "a"), feed("new", "B", "i", null, "g", "a")))
    }

    @Test
    fun `another show of the same publisher is not`() {
        val none = emptyMap<String, String>()
        assertEquals(none, find(feed("old"), feed("new")))
        assertEquals(none, find(feed("old", "A", "i", "w"), feed("new", "B", "i", "w")))
        assertEquals("shared bonus episode", none, find(feed("old", "A", "i", "w", "g", "a"), feed("new", "B", "j", "w", "g", "a")))
        assertEquals(none, find(feed("old", "", "i", "w"), feed("new", "", "i", "w")))
    }

    @Test
    fun `the best match counts`() {
        assertEquals(mapOf("old" to "b"), find(feed("old", website = "w", guid = "g"), feed("a", website = "w"), feed("b", website = "w", guid = "g")))
    }
}
