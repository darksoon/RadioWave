// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import de.darksoon.radiowave.core.podcast.TestResources
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppleChartsParserTest {

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private fun text(path: String) = String(TestResources.bytes(path), Charsets.UTF_8)

    @Test fun `marketing tools v2 format`() {
        val items = AppleChartsParser.parse(json, text("charts/marketing.json"), requestedGenre = null)

        assertEquals(listOf(1001L, 1002L, 1005L), items.map { it.collectionId })
        val one = items[0]
        assertEquals("Show One", one.title)
        assertEquals("Host One", one.author)
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/Podcasts1/v4/aa/one.jpg/400x400bb.png", one.artworkUrl)
        assertEquals(PodcastGenre.NEWS.appleId, one.genreId)

        val two = items[1]
        assertEquals("Show & Two", two.title)
        assertEquals("Host Two & Friends", two.author)
        // Subgenre 1527 is unknown, the next listed top-level genre is used.
        assertEquals(PodcastGenre.COMEDY.appleId, two.genreId)
        assertTrue(two.artworkUrl!!.endsWith("/400x400bb.jpg"))

        // Non-http artwork is dropped, the entry stays.
        assertNull(items[2].artworkUrl)
        assertNull(items[2].genreId)
    }

    @Test fun `classic itunes rss format`() {
        val items = AppleChartsParser.parse(json, text("charts/legacy.json"), requestedGenre = null)

        assertEquals(listOf(2001L, 2002L), items.map { it.collectionId })
        val crime = items[0]
        assertEquals("Crime Time", crime.title)
        assertEquals("Detective", crime.author)
        // Largest offered size (170), asked for at 400 px.
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/Podcasts3/v4/cc/crime.jpg/400x400bb.png", crime.artworkUrl)
        assertEquals(PodcastGenre.TRUE_CRIME.appleId, crime.genreId)
        assertNull(items[1].artworkUrl)
        assertNull(items[1].genreId)
    }

    @Test fun `category chart tags every entry with the requested genre`() {
        val items = AppleChartsParser.parse(json, text("charts/legacy.json"), requestedGenre = PodcastGenre.NEWS)
        assertEquals(listOf(1489, 1489), items.map { it.genreId })
    }

    @Test fun `classic feed with a single entry object`() {
        val items = AppleChartsParser.parse(json, text("charts/legacy-single.json"), requestedGenre = null)
        assertEquals(listOf(3001L), items.map { it.collectionId })
        assertEquals("Solo", items.single().author)
    }

    @Test fun `empty or unexpected documents give an empty list`() {
        assertEquals(emptyList<ChartPodcast>(), AppleChartsParser.parse(json, """{"feed":{}}""", null))
        assertEquals(emptyList<ChartPodcast>(), AppleChartsParser.parse(json, """[]""", null))
        assertEquals(emptyList<ChartPodcast>(), AppleChartsParser.parse(json, """{"feed":{"entry":"x"}}""", null))
    }

    @Test fun `artwork size rewrite`() {
        assertEquals(
            "https://a.example/x/400x400bb.jpg",
            AppleChartsParser.largerArtwork("https://a.example/x/170x170bb.jpg"),
        )
        assertEquals("https://a.example/plain.jpg", AppleChartsParser.largerArtwork("https://a.example/plain.jpg"))
        assertNull(AppleChartsParser.largerArtwork("file:///x/100x100bb.jpg"))
    }
}
