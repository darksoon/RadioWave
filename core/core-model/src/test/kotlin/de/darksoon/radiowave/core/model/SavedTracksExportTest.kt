// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class SavedTracksExportTest {

    private fun track(title: String, artist: String? = null) =
        SavedTrack(id = title, title = title, artist = artist, stationName = "Radio Bob", savedAt = 1L)

    /** The data rows without byte order mark and header. */
    private fun rows(vararg tracks: SavedTrack): String =
        SavedTracksExport.toCsv(tracks.toList()).removePrefix("\uFEFFtitle,artist\r\n")

    @Test
    fun `header and rows in list order`() {
        assertEquals(
            "\uFEFFtitle,artist\r\n\"Waterloo\",\"ABBA\"\r\n\"Only Title\",\"\"\r\n",
            SavedTracksExport.toCsv(listOf(track("Waterloo", "ABBA"), track("Only Title"))),
        )
    }

    @Test
    fun `empty list is only the header`() {
        assertEquals("\uFEFFtitle,artist\r\n", SavedTracksExport.toCsv(emptyList()))
        assertEquals("", SavedTracksExport.toText(emptyList()))
    }

    @Test
    fun `quotes, commas, line breaks and umlauts stay inside their cell`() {
        assertEquals("\"Say \"\"Hi\"\", ok\",\"Die Ärzte\"\r\n", rows(track("Say \"Hi\", ok", "Die Ärzte")))
        assertEquals("\"One\nTwo\",\"A\r\nB\"\r\n", rows(track("One\nTwo", "A\r\nB")))
    }

    @Test
    fun `cells that would run as a formula are defused`() {
        listOf("=1+1", "+49", "-1", "@SUM(A1)", "＝1").forEach { text ->
            assertEquals("\"'$text\",\"'$text\"\r\n", rows(track(text, text)))
        }
        // Leading white space does not hide the formula.
        assertEquals("\"'=1+1\",\"\"\r\n", rows(track("\t =1+1")))
        assertEquals(
            "\"'=HYPERLINK(\"\"http://x\"\")\",\"\"\r\n",
            rows(track("=HYPERLINK(\"http://x\")")),
        )
    }

    @Test
    fun `formula behind a semicolon is defused, normal text is untouched`() {
        assertEquals("\"x;'=1+1\",\"y; '@z\"\r\n", rows(track("x;=1+1", "y; @z")))
        assertEquals("\"9-to-5 = fun + more; ok\",\"P!nk\"\r\n", rows(track("9-to-5 = fun + more; ok", "P!nk")))
    }

    @Test
    fun `text has one song per line`() {
        assertEquals(
            "ABBA - Waterloo\nOnly Title\nA B - One Two",
            SavedTracksExport.toText(listOf(track("Waterloo", "ABBA"), track("Only Title"), track("One\r\nTwo", "A\nB"))),
        )
    }
}
