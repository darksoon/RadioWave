// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackInfoTest {

    @Test
    fun `real artist and title are kept and trimmed`() {
        val track = TrackInfo.fromMetadata(" Queen ", " Bohemian Rhapsody ", "Radio Bob")
        assertEquals(TrackInfo("Queen", "Bohemian Rhapsody"), track)
        assertEquals("Queen – Bohemian Rhapsody", track?.displayLine)
    }

    @Test
    fun `station name or empty metadata is not a song`() {
        assertNull(TrackInfo.fromMetadata(null, null, "Radio Bob"))
        assertNull(TrackInfo.fromMetadata("Queen", "   ", "Radio Bob"))
        assertNull(TrackInfo.fromMetadata(null, "RADIO BOB", "Radio Bob"))
        assertNull(TrackInfo.fromMetadata(StreamMetadata(title = "Radio Bob"), "Radio Bob"))
    }

    @Test
    fun `artist that repeats the station or title is dropped`() {
        assertEquals(TrackInfo(null, "Song"), TrackInfo.fromMetadata("Radio Bob", "Song", "Radio Bob"))
        assertEquals(TrackInfo(null, "Song"), TrackInfo.fromMetadata("song", "Song", null))
        assertEquals("Song", TrackInfo.fromMetadata(null, "Song", null)?.displayLine)
    }

    @Test
    fun `spotify search url encodes artist and title as one path segment`() {
        val track = TrackInfo("AC/DC", "Highway to Hell & more?")
        assertEquals(
            "https://open.spotify.com/search/AC%2FDC%20Highway%20to%20Hell%20%26%20more%3F",
            track.spotifySearchUrl,
        )
        assertEquals(
            "https://open.spotify.com/search/Bj%C3%B6rk%20J%C3%B3ga",
            TrackInfo("Björk", "Jóga").spotifySearchUrl,
        )
        assertEquals("https://open.spotify.com/search/Only%20Title", TrackInfo(null, "Only Title").spotifySearchUrl)
    }
}
