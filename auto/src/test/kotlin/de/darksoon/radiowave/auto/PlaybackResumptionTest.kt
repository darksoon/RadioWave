package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.model.Station
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackResumptionTest {

    private fun station(id: String, url: String = "https://stream.example/$id") =
        Station(uuid = id, name = id, streamUrl = url)

    @Test
    fun `last station wins over favorites and recents`() {
        val picked = PlaybackResumption.pickStation(
            lastStation = station("last"),
            favorites = listOf(station("fav")),
            recents = listOf(station("recent")),
        )
        assertEquals("last", picked?.uuid)
    }

    @Test
    fun `falls back to first favorite, then first recent`() {
        assertEquals(
            "fav1",
            PlaybackResumption.pickStation(null, listOf(station("fav1"), station("fav2")), listOf(station("r")))?.uuid,
        )
        assertEquals(
            "r1",
            PlaybackResumption.pickStation(null, emptyList(), listOf(station("r1"), station("r2")))?.uuid,
        )
    }

    @Test
    fun `nothing to resume returns null`() {
        assertNull(PlaybackResumption.pickStation(null, emptyList(), emptyList()))
    }

    @Test
    fun `non-http streams are skipped`() {
        val picked = PlaybackResumption.pickStation(
            lastStation = station("last", url = "file:///sdcard/evil.mp3"),
            favorites = listOf(station("fav", url = "content://x/y"), station("ok")),
            recents = emptyList(),
        )
        assertEquals("ok", picked?.uuid)
    }

    @Test
    fun `scheme check is case-insensitive and rejects blanks`() {
        assertTrue(PlaybackResumption.isResumableStreamUrl("HTTPS://a.example/s"))
        assertTrue(PlaybackResumption.isResumableStreamUrl(" http://a.example/s"))
        assertFalse(PlaybackResumption.isResumableStreamUrl(""))
        assertFalse(PlaybackResumption.isResumableStreamUrl("a.example/stream"))
        assertFalse(PlaybackResumption.isResumableStreamUrl("rtsp://a.example/s"))
    }
}
