// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamTitleParserTest {

    private fun parts(artist: String?, title: String) = StreamTitleParser.Parts(artist, title)

    @Test
    fun `common separators split artist and title`() {
        assertEquals(parts("Queen", "Bohemian Rhapsody"), StreamTitleParser.split("Queen - Bohemian Rhapsody"))
        assertEquals(parts("Queen", "Bohemian Rhapsody"), StreamTitleParser.split("Queen – Bohemian Rhapsody"))
        assertEquals(parts("Queen", "Bohemian Rhapsody"), StreamTitleParser.split("Queen — Bohemian Rhapsody"))
        assertEquals(parts("Queen", "Bohemian Rhapsody"), StreamTitleParser.split("Queen | Bohemian Rhapsody"))
        assertEquals(parts("Queen", "Bohemian Rhapsody"), StreamTitleParser.split("Queen / Bohemian Rhapsody"))
        assertEquals(parts("Queen", "Bohemian Rhapsody"), StreamTitleParser.split("Queen ~ Bohemian Rhapsody"))
    }

    @Test
    fun `only the first separator splits`() {
        assertEquals(parts("Artist", "Song - Radio Edit"), StreamTitleParser.split("Artist - Song - Radio Edit"))
    }

    @Test
    fun `separators without surrounding spaces do not split`() {
        assertEquals(parts(null, "AC/DC"), StreamTitleParser.split("AC/DC"))
        assertEquals(parts(null, "Jay-Z"), StreamTitleParser.split("Jay-Z"))
        assertEquals(parts(null, "Song: Live at Wembley"), StreamTitleParser.split("Song: Live at Wembley"))
        assertEquals(parts("AC/DC", "Thunderstruck"), StreamTitleParser.split("AC/DC - Thunderstruck"))
    }

    @Test
    fun `text without separator is a title without artist`() {
        assertEquals(parts(null, "Die Morningshow"), StreamTitleParser.split("  Die Morningshow "))
    }

    @Test
    fun `blank text is nothing`() {
        assertNull(StreamTitleParser.split("   "))
    }

    @Test
    fun `separator detection`() {
        assertTrue(StreamTitleParser.hasSeparator("A / B"))
        assertFalse(StreamTitleParser.hasSeparator("A/B"))
    }
}
