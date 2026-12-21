// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

import de.darksoon.radiowave.core.podcast.TestResources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PodrollParserTest {

    private val parser = RssParser()
    private val base = "https://rec.example.com/feed.xml"

    @Test fun `podroll keeps show entries with a usable feed url`() {
        val feed = parser.parse(TestResources.bytes("feeds/podroll.xml"), baseUrl = base)
        assertEquals(
            listOf(
                PodrollItem("https://friend.example.com/feed.xml", "917393e3-1b1e-5cef-ace4-edaa54e1f810"),
                // Relative URL resolved against the feed; guid-only, file:, music and episode entries dropped.
                PodrollItem("https://rec.example.com/relative/feed.rss", null),
            ),
            feed.podroll,
        )
        assertEquals(1, feed.episodes.size)
    }

    @Test fun `top-level categories only, without duplicates`() {
        val feed = parser.parse(TestResources.bytes("feeds/podroll.xml"), baseUrl = base)
        assertEquals(listOf("Society & Culture", "Comedy"), feed.categories)
    }

    @Test fun `feeds without the tags give empty lists`() {
        val feed = parser.parse(TestResources.bytes("feeds/standard.xml"), baseUrl = "https://example.com/feed.xml")
        assertTrue(feed.podroll.isEmpty())
    }

    @Test fun `header parse stops at the first item and accepts a cut-off feed`() {
        val bytes = TestResources.bytes("feeds/podroll.xml")
        val text = String(bytes, Charsets.UTF_8)
        // Cut in the middle of the first item, as a size-limited download would.
        val cut = text.substring(0, text.indexOf("<guid>")).toByteArray(Charsets.UTF_8)
        val header = parser.parseHeader(cut, baseUrl = base)
        assertEquals("Recommender Show", header.title)
        assertEquals("Rec Host", header.author)
        assertEquals("https://rec.example.com/cover.jpg", header.artworkUrl)
        assertTrue(header.episodes.isEmpty())
    }
}
