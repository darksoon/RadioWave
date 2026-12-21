// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import de.darksoon.radiowave.core.model.NowPlayingTitleParser.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NowPlayingTitleParserTest {

    // Formats as shipped by the Now Playing app ("song_format_string") in a few languages.
    private val en = "%1\$s by %2\$s"
    private val de = "„%1\$s“ von %2\$s"
    private val fr = "%1\$s par %2\$s"
    private val pl = "%2\$s – %1\$s"
    private val tr = "%2\$s - %1\$s"
    private val ko = "%2\$s의 %1\$s"
    private val ja = "%1\$s（%2\$s）"
    private val ru = "\"%1\$s\", %2\$s"
    private val uk = "\"%1\$s\", виконавець: %2\$s"
    private val ar = "\u202B%1\$s بصوت %2\$s"

    @Test
    fun `english format`() {
        assertEquals(Song("Bohemian Rhapsody", "Queen"), NowPlayingTitleParser.parse("Bohemian Rhapsody by Queen", en))
    }

    @Test
    fun `connector inside the song title stays in the title`() {
        assertEquals(Song("Stand by Me", "Ben E. King"), NowPlayingTitleParser.parse("Stand by Me by Ben E. King", en))
        assertEquals(Song("Stand by Me", "Ben E. King"), NowPlayingTitleParser.parse("Stand by Me by Ben E. King"))
    }

    @Test
    fun `german format with typographic quotes`() {
        assertEquals(Song("Open Your Eyes", "Guano Apes"), NowPlayingTitleParser.parse("„Open Your Eyes“ von Guano Apes", de))
    }

    @Test
    fun `german format matches plain quotes too`() {
        assertEquals(Song("Open Your Eyes", "Guano Apes"), NowPlayingTitleParser.parse("\"Open Your Eyes\" von Guano Apes", de))
    }

    @Test
    fun `german text without the format falls back to the quoted wording`() {
        assertEquals(Song("Open Your Eyes", "Guano Apes"), NowPlayingTitleParser.parse("\"Open Your Eyes\" von Guano Apes"))
        assertEquals(Song("Open Your Eyes", "Guano Apes"), NowPlayingTitleParser.parse("„Open Your Eyes“ von Guano Apes"))
    }

    @Test
    fun `french format`() {
        assertEquals(Song("La Vie en rose", "Édith Piaf"), NowPlayingTitleParser.parse("La Vie en rose par Édith Piaf", fr))
    }

    @Test
    fun `artist first formats need the format`() {
        assertEquals(Song("Dziwny jest ten świat", "Czesław Niemen"), NowPlayingTitleParser.parse("Czesław Niemen – Dziwny jest ten świat", pl))
        assertEquals(Song("Şımarık", "Tarkan"), NowPlayingTitleParser.parse("Tarkan - Şımarık", tr))
        assertEquals(Song("Dynamite", "BTS"), NowPlayingTitleParser.parse("BTS의 Dynamite", ko))
        // Without the format the order is unknown: no guess.
        assertNull(NowPlayingTitleParser.parse("Tarkan - Şımarık"))
    }

    @Test
    fun `artist first with a dash in the song title`() {
        assertEquals(Song("Song - Remastered 2011", "Artist"), NowPlayingTitleParser.parse("Artist - Song - Remastered 2011", tr))
    }

    @Test
    fun `japanese brackets`() {
        assertEquals(Song("夜に駆ける", "YOASOBI"), NowPlayingTitleParser.parse("夜に駆ける（YOASOBI）", ja))
    }

    @Test
    fun `russian and ukrainian quoted formats`() {
        assertEquals(Song("Кукушка", "Кино"), NowPlayingTitleParser.parse("\"Кукушка\", Кино", ru))
        assertEquals(Song("Обійми", "Океан Ельзи"), NowPlayingTitleParser.parse("\"Обійми\", виконавець: Океан Ельзи", uk))
        // Fallback without the format.
        assertEquals(Song("Кукушка", "Кино"), NowPlayingTitleParser.parse("\"Кукушка\", Кино"))
        assertEquals(Song("Обійми", "Океан Ельзи"), NowPlayingTitleParser.parse("\"Обійми\", виконавець: Океан Ельзи"))
    }

    @Test
    fun `bidi marks are ignored`() {
        assertEquals(Song("Song", "Artist"), NowPlayingTitleParser.parse("\u202BSong بصوت Artist\u202C", ar))
    }

    @Test
    fun `fallback connectors of other languages`() {
        assertEquals(Song("Hijo de la Luna", "Mecano"), NowPlayingTitleParser.parse("Hijo de la Luna de Mecano"))
        assertEquals(Song("Song", "Paco de Lucía"), NowPlayingTitleParser.parse("Song by Paco de Lucía"))
        assertEquals(Song("Volare", "Domenico Modugno"), NowPlayingTitleParser.parse("Volare di Domenico Modugno"))
        assertEquals(Song("Dancing Queen", "ABBA"), NowPlayingTitleParser.parse("Dancing Queen av ABBA"))
    }

    @Test
    fun `text that does not fit the format falls back`() {
        // App updated its wording: the known English wording still works.
        assertEquals(Song("Song", "Artist"), NowPlayingTitleParser.parse("Song by Artist", de))
    }

    @Test
    fun `no song in the text`() {
        assertNull(NowPlayingTitleParser.parse(null))
        assertNull(NowPlayingTitleParser.parse("   "))
        assertNull(NowPlayingTitleParser.parse("Now Playing", en))
        assertNull(NowPlayingTitleParser.parse("Tap to see your song history", en))
        assertNull(NowPlayingTitleParser.parse(" by Artist", en))
        assertNull(NowPlayingTitleParser.parse("Song by ", en))
    }

    @Test
    fun `overlong fields are rejected`() {
        val long = "x".repeat(NowPlayingTitleParser.MAX_FIELD_LENGTH + 1)
        assertNull(NowPlayingTitleParser.parse("$long by Artist", en))
    }

    @Test
    fun `overlong text is rejected before matching`() {
        val text = "a".repeat(NowPlayingTitleParser.MAX_TEXT_LENGTH) + " by Artist"
        assertNull(NowPlayingTitleParser.parse(text, en))
        assertNull(NowPlayingTitleParser.parse(text))
        // An overlong format is ignored, the text still parses with the fallback.
        assertEquals(Song("Song", "Artist"), NowPlayingTitleParser.parse("Song by Artist", "x".repeat(1_000) + en))
    }

    @Test
    fun `format without both arguments is ignored`() {
        assertEquals(Song("Song", "Artist"), NowPlayingTitleParser.parse("Song by Artist", "%s"))
    }
}
