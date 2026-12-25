// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import de.darksoon.radiowave.core.model.Station
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TitleTimelineTest {
    private val station = Station(uuid = "s", name = "Radio Beispiel", streamUrl = "https://example.com/s")
    private val titles = TitleTimeline()

    @Test
    fun `the title belongs to the audible position`() {
        titles.add(10L, "Mira Klang - Nachtlichter")
        titles.add(50L, "Lenn Hart - Wieder hier")
        titles.add(80L, "")

        assertNull(titles.at(9L))
        assertEquals("Mira Klang - Nachtlichter", titles.at(10L))
        assertEquals("Mira Klang - Nachtlichter", titles.at(49L))
        assertEquals("Lenn Hart - Wieder hier", titles.at(50L))
        assertEquals("", titles.at(99L))
    }

    @Test
    fun `songs leave out slogans and count an interrupted song once`() {
        titles.add(0L, "Radio Beispiel")
        titles.add(10L, "Mira Klang - Nachtlichter")
        titles.add(20L, "Radio Beispiel - die besten Hits")
        titles.add(25L, "Mira Klang - Nachtlichter")
        titles.add(50L, "Lenn Hart - Wieder hier")

        assertEquals(
            listOf(
                TitleTimeline.Song(10L, "Nachtlichter", "Mira Klang"),
                TitleTimeline.Song(50L, "Wieder hier", "Lenn Hart"),
            ),
            titles.songs(station, 0L, 100L),
        )
    }

    @Test
    fun `a song running when the window begins starts there`() {
        titles.add(10L, "Mira Klang - Nachtlichter")
        titles.add(50L, "Lenn Hart - Wieder hier")

        assertEquals(listOf(30L, 50L), titles.songs(station, 30L, 100L).map { it.startUs })
        assertEquals(listOf(60L), titles.songs(station, 60L, 100L).map { it.startUs })
    }

    @Test
    fun `dropping keeps the title that is still running`() {
        titles.add(10L, "A - Eins")
        titles.add(50L, "B - Zwei")
        titles.dropBefore(60L)

        assertNull(titles.at(49L))
        assertEquals("B - Zwei", titles.at(60L))
    }
}
