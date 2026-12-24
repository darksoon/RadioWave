// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicAppTest {

    @Test
    fun `spotify search url encodes artist and title as one path segment`() {
        val track = TrackInfo("AC/DC", "Highway to Hell & more?")
        assertEquals(
            "https://open.spotify.com/search/AC%2FDC%20Highway%20to%20Hell%20%26%20more%3F",
            MusicApp.SPOTIFY.searchUrl(track),
        )
        assertEquals(
            "https://open.spotify.com/search/Bj%C3%B6rk%20J%C3%B3ga",
            MusicApp.SPOTIFY.searchUrl(TrackInfo("Björk", "Jóga")),
        )
        assertEquals("https://open.spotify.com/search/Only%20Title", MusicApp.SPOTIFY.searchUrl(TrackInfo(null, "Only Title")))
    }

    @Test
    fun `other services use their own search address`() {
        val track = TrackInfo("ABBA", "Waterloo")
        assertEquals("https://music.youtube.com/search?q=ABBA%20Waterloo", MusicApp.YOUTUBE_MUSIC.searchUrl(track))
        assertEquals("https://www.deezer.com/search/ABBA%20Waterloo", MusicApp.DEEZER.searchUrl(track))
        assertEquals("https://music.apple.com/search?term=ABBA%20Waterloo", MusicApp.APPLE_MUSIC.searchUrl(track))
        assertEquals("https://music.amazon.com/search/ABBA%20Waterloo", MusicApp.AMAZON_MUSIC.searchUrl(track))
        assertEquals("https://tidal.com/search?q=ABBA%20Waterloo", MusicApp.TIDAL.searchUrl(track))
    }

    @Test
    fun `slashes never reach services whose link breaks on them`() {
        val track = TrackInfo("AC/DC", "One / Two\\Three")
        assertEquals("https://www.deezer.com/search/AC%20DC%20One%20Two%20Three", MusicApp.DEEZER.searchUrl(track))
        assertEquals("https://music.amazon.com/search/AC%20DC%20One%20Two%20Three", MusicApp.AMAZON_MUSIC.searchUrl(track))
        assertTrue(MusicApp.APPLE_MUSIC.searchUrl(track).contains("AC%2FDC"))
    }

    @Test
    fun `station text cannot add parameters or leave the search page`() {
        val track = TrackInfo("a&b=c#d", "../../x?y=\"1\" 100%")
        MusicApp.entries.forEach { app ->
            val base = app.searchUrl(TrackInfo(null, "x")).removeSuffix("x")
            val url = app.searchUrl(track)
            assertTrue(url, url.startsWith(base))
            val query = url.removePrefix(base)
            assertFalse(url, query.any { it in "&#?=/\"+ " })
        }
    }

    @Test
    fun `stored id is read back and unknown values fall back to spotify`() {
        MusicApp.entries.forEach { assertEquals(it, MusicApp.fromId(it.id)) }
        assertEquals(MusicApp.SPOTIFY, MusicApp.fromId(null))
        assertEquals(MusicApp.SPOTIFY, MusicApp.fromId("napster"))
    }
}
