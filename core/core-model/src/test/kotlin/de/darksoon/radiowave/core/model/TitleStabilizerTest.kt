// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import de.darksoon.radiowave.core.model.TitleStabilizer.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleStabilizerTest {

    private val station = "s1"
    private val stationName = "Radio Bob"

    /** Feeds titles through the stabilizer like the player does and records what is shown. */
    private class Simulator(val stationKey: String = "s1", val stationName: String = "Radio Bob") {
        var shown: String? = null
        var pending: TitleStabilizer.Pending? = null
        var holdUntil: Long? = null
        val shownHistory = mutableListOf<String?>()

        fun offer(text: String, nowMs: Long) {
            handle(TitleStabilizer.offer(shown, pending, text, nowMs, stationKey, stationName))
        }

        /** Runs the hold check if it is due at [nowMs] (like the delayed job in the player). */
        fun advanceTo(nowMs: Long) {
            val due = holdUntil ?: return
            if (nowMs < due) return
            handle(TitleStabilizer.onHoldExpired(pending, nowMs, stationKey, stationName))
        }

        private fun handle(result: TitleStabilizer.Result) {
            pending = result.pending
            when (val action = result.action) {
                Action.Keep -> if (result.pending == null) holdUntil = null
                is Action.Show -> {
                    holdUntil = null
                    shown = action.text
                    shownHistory += action.text
                }
                is Action.HoldUntil -> holdUntil = action.atMs
            }
        }
    }

    // --- real changes -----------------------------------------------------------------

    @Test
    fun `first title is shown immediately`() {
        val result = TitleStabilizer.offer(null, null, "Queen - Bohemian Rhapsody", 0, station, stationName)
        assertEquals(Action.Show("Queen - Bohemian Rhapsody"), result.action)
        assertNull(result.pending)
    }

    @Test
    fun `real song change is shown immediately without hold`() {
        val result = TitleStabilizer.offer(
            shown = "Queen - Bohemian Rhapsody",
            pending = null,
            candidate = "ABBA - Waterloo",
            nowMs = 1_000,
            stationKey = station,
            stationName = stationName,
        )
        assertEquals(Action.Show("ABBA - Waterloo"), result.action)
    }

    @Test
    fun `same artist with a different song is a real change`() {
        val result = TitleStabilizer.offer("Taylor Swift - Love Story", null, "Taylor Swift - Lover", 0, station, stationName)
        assertEquals(Action.Show("Taylor Swift - Lover"), result.action)
    }

    @Test
    fun `short titles of the same artist are real changes`() {
        assertFalse(TitleStabilizer.isSameTitle("Michael Jackson - Bad", "Michael Jackson - Ben"))
        assertFalse(TitleStabilizer.isSameTitle("Scooter - Fire", "Scooter - Fade"))
        val result = TitleStabilizer.offer("Michael Jackson - Bad", null, "Michael Jackson - Ben", 0, station, stationName)
        assertEquals(Action.Show("Michael Jackson - Ben"), result.action)
    }

    @Test
    fun `long title with one edit is the same, with two edits it is not`() {
        assertTrue(TitleStabilizer.isSameTitle("Toto - Africa Remastered", "Toto - Africa Remasterd"))
        assertFalse(TitleStabilizer.isSameTitle("Toto - Hold the Line", "Toto - Hold the Lime!"))
    }

    @Test
    fun `typo in the artist keeps the title`() {
        assertTrue(TitleStabilizer.isSameTitle("Michael Jackson - Bad", "Micheal Jackson - Bad"))
        assertFalse(TitleStabilizer.isSameTitle("Michael Jackson - Bad", "Run DMC - Bad"))
    }

    @Test
    fun `remix of the same song is a real change`() {
        assertFalse(TitleStabilizer.isSameTitle("Rihanna - Umbrella", "Rihanna - Umbrella (Remix)"))
    }

    @Test
    fun `different numbers are a real change even with one character difference`() {
        assertFalse(
            TitleStabilizer.isSameTitle(
                "Pink Floyd - Another Brick in the Wall, Part 1",
                "Pink Floyd - Another Brick in the Wall, Part 2",
            ),
        )
        assertFalse(TitleStabilizer.isSameTitle("Prince - 1999", "Prince - 1998"))
    }

    @Test
    fun `real change during a pending hold replaces the pending value at once`() {
        val sim = Simulator()
        sim.offer("Queen - Bohemian Rhapsody", 0)
        sim.offer("", 1_000)
        assertEquals(46_000L, sim.holdUntil)
        sim.offer("ABBA - Waterloo", 2_000)
        assertEquals("ABBA - Waterloo", sim.shown)
        assertNull(sim.pending)
        assertNull(sim.holdUntil)
    }

    // --- flicker of the same title ------------------------------------------------------

    @Test
    fun `case and whitespace changes keep the shown title`() {
        val shown = "Queen - Bohemian Rhapsody"
        listOf(
            "QUEEN - BOHEMIAN RHAPSODY",
            "queen - bohemian rhapsody",
            "  Queen   -  Bohemian Rhapsody  ",
            "Queen\t-\tBohemian Rhapsody",
            "Queen - Bohemian\u00A0Rhapsody",
        ).forEach { candidate ->
            val result = TitleStabilizer.offer(shown, null, candidate, 0, station, stationName)
            assertEquals("for '$candidate'", Action.Keep, result.action)
        }
    }

    @Test
    fun `small typo fixes keep the shown title`() {
        val shown = "Queen - Bohemian Rhapsody"
        listOf("Queen - Bohemian Rhapsdy", "Queen - Bohemian Rhapsody.", "Queen – Bohemian Rhapsody").forEach { candidate ->
            assertEquals("for '$candidate'", Action.Keep, TitleStabilizer.offer(shown, null, candidate, 0, station, stationName).action)
        }
    }

    @Test
    fun `similarity threshold is respected`() {
        // 2 edits on 20 characters = 0.10 → same
        assertTrue(TitleStabilizer.isSameTitle("abcdefghijklmnopqrst", "abcdefghijklmnopqrXY"))
        // 4 edits on 20 characters = 0.20 → different
        assertFalse(TitleStabilizer.isSameTitle("abcdefghijklmnopqrst", "abcdefghijklmnopWXYZ"))
        // custom threshold
        assertTrue(
            TitleStabilizer.isSameTitle(
                "abcdefghijklmnopqrst",
                "abcdefghijklmnopWXYZ",
                TitleStabilizer.Config(similarityThreshold = 0.25),
            ),
        )
    }

    @Test
    fun `same title flicker never produces a second show`() {
        val sim = Simulator()
        sim.offer("Queen - Bohemian Rhapsody", 0)
        sim.offer("QUEEN - Bohemian Rhapsody", 500)
        sim.offer("Queen  - Bohemian Rhapsody", 900)
        sim.offer("Queen - Bohemian Rhapsody", 1_500)
        assertEquals(listOf<String?>("Queen - Bohemian Rhapsody"), sim.shownHistory)
    }

    // --- empty and short interruptions --------------------------------------------------

    @Test
    fun `short empty value between two frames of the same song is dropped`() {
        val sim = Simulator()
        sim.offer("Queen - Bohemian Rhapsody", 0)
        sim.offer("", 1_000)
        sim.offer("Queen - Bohemian Rhapsody", 2_000)
        sim.advanceTo(10_000)
        assertEquals("Queen - Bohemian Rhapsody", sim.shown)
        assertEquals(1, sim.shownHistory.size)
    }

    @Test
    fun `empty value that stays clears the title only after the long hold time`() {
        val sim = Simulator()
        sim.offer("Queen - Bohemian Rhapsody", 0)
        sim.offer("", 1_000)
        sim.advanceTo(6_000)
        assertEquals("Queen - Bohemian Rhapsody", sim.shown)
        sim.advanceTo(45_999)
        assertEquals("Queen - Bohemian Rhapsody", sim.shown)
        sim.advanceTo(46_000)
        assertNull(sim.shown)
    }

    @Test
    fun `filler sent again and again in the middle of a song never clears it`() {
        val sim = Simulator()
        sim.offer("Queen - Bohemian Rhapsody", 0)
        var now = 0L
        repeat(10) {
            now += 10_000
            sim.offer("", now)
            sim.advanceTo(now + 5_000)
            sim.offer("Radio Bob", now + 6_000)
            sim.advanceTo(now + 8_000)
            sim.offer("Queen - Bohemian Rhapsody", now + 9_000)
        }
        sim.advanceTo(now + 100_000)
        assertEquals(listOf<String?>("Queen - Bohemian Rhapsody"), sim.shownHistory)
    }

    @Test
    fun `new title during the filler hold is shown at once`() {
        val sim = Simulator()
        sim.offer("Queen - Bohemian Rhapsody", 0)
        sim.offer("", 1_000)
        sim.offer("ABBA - Waterloo", 20_000)
        sim.advanceTo(100_000)
        assertEquals(listOf<String?>("Queen - Bohemian Rhapsody", "ABBA - Waterloo"), sim.shownHistory)
    }

    @Test
    fun `repeated empty values do not restart the hold`() {
        val sim = Simulator()
        sim.offer("Queen - Bohemian Rhapsody", 0)
        sim.offer("", 1_000)
        sim.offer("   ", 3_000)
        sim.offer("Radio Bob", 5_000)
        assertEquals(46_000L, sim.holdUntil)
        sim.advanceTo(46_000)
        assertNull(sim.shown)
    }

    @Test
    fun `empty value with nothing shown does nothing`() {
        val result = TitleStabilizer.offer(null, null, "", 0, station, stationName)
        assertEquals(Action.Keep, result.action)
        assertNull(result.pending)
    }

    @Test
    fun `very short values are held`() {
        listOf("-", "...", "a", "ab", "♪♪", "🎵 🎵").forEach { candidate ->
            val result = TitleStabilizer.offer("Queen - Bohemian Rhapsody", null, candidate, 0, station, stationName)
            assertTrue("for '$candidate'", result.action is Action.HoldUntil)
        }
    }

    @Test
    fun `short real title on an empty screen is shown directly`() {
        val result = TitleStabilizer.offer(null, null, "U2", 0, station, stationName)
        assertEquals(Action.Show("U2"), result.action)
    }

    // --- slogans and station name ---------------------------------------------------------

    @Test
    fun `station name interrupting a song is held and dropped when the song returns`() {
        val sim = Simulator()
        sim.offer("Queen - Bohemian Rhapsody", 0)
        sim.offer("RADIO BOB", 1_000)
        assertNotNullHold(sim)
        sim.offer("Queen - Bohemian Rhapsody", 3_000)
        sim.advanceTo(20_000)
        assertEquals(listOf<String?>("Queen - Bohemian Rhapsody"), sim.shownHistory)
    }

    @Test
    fun `station name that stays clears the title instead of showing the name`() {
        val sim = Simulator()
        sim.offer("Queen - Bohemian Rhapsody", 0)
        sim.offer("Radio Bob", 1_000)
        sim.advanceTo(6_000)
        assertEquals("Queen - Bohemian Rhapsody", sim.shown)
        sim.advanceTo(46_000)
        assertNull(sim.shown)
    }

    @Test
    fun `slogan containing the station name is held`() {
        val sim = Simulator()
        sim.offer("Queen - Bohemian Rhapsody", 0)
        sim.offer("Radio Bob - die beste Rockmusik", 1_000)
        assertEquals("Queen - Bohemian Rhapsody", sim.shown)
        sim.offer("Queen - Bohemian Rhapsody", 4_000)
        sim.advanceTo(20_000)
        assertEquals("Queen - Bohemian Rhapsody", sim.shown)
        assertEquals(1, sim.shownHistory.size)
    }

    @Test
    fun `ad text without separator is held while a song is shown`() {
        val sim = Simulator()
        sim.offer("Queen - Bohemian Rhapsody", 0)
        sim.offer("Jetzt Tickets sichern!", 1_000)
        assertEquals("Queen - Bohemian Rhapsody", sim.shown)
        sim.offer("Queen - Bohemian Rhapsody", 3_000)
        sim.advanceTo(20_000)
        assertEquals(listOf<String?>("Queen - Bohemian Rhapsody"), sim.shownHistory)
    }

    @Test
    fun `text without separator that stays is shown after the hold time`() {
        val sim = Simulator()
        sim.offer("Queen - Bohemian Rhapsody", 0)
        sim.offer("Die Morningshow", 1_000)
        sim.advanceTo(5_000)
        assertEquals("Queen - Bohemian Rhapsody", sim.shown)
        sim.advanceTo(6_000)
        assertEquals("Die Morningshow", sim.shown)
    }

    @Test
    fun `slogan followed by a new song shows the new song at once`() {
        val sim = Simulator()
        sim.offer("Queen - Bohemian Rhapsody", 0)
        sim.offer("Radio Bob", 1_000)
        sim.offer("ABBA - Waterloo", 1_500)
        assertEquals("ABBA - Waterloo", sim.shown)
        sim.advanceTo(20_000)
        assertEquals("ABBA - Waterloo", sim.shown)
    }

    @Test
    fun `station without separators shows each new title immediately`() {
        val sim = Simulator()
        sim.offer("Bohemian Rhapsody", 0)
        sim.offer("Waterloo", 1_000)
        assertEquals("Waterloo", sim.shown)
    }

    @Test
    fun `short station names are not matched inside other text`() {
        assertFalse(TitleStabilizer.mentionsStationName("Queen - Radio Ga Ga", "Ga"))
        assertTrue(TitleStabilizer.mentionsStationName("GA", "Ga"))
        assertTrue(TitleStabilizer.mentionsStationName("Hits auf RADIO BOB!", "Radio Bob"))
        assertFalse(TitleStabilizer.mentionsStationName("Queen - Bohemian Rhapsody", null))
        // whole words only, at least five characters
        assertFalse(TitleStabilizer.mentionsStationName("Imagine Dragons - Radioactive", "Radio"))
        assertTrue(TitleStabilizer.mentionsStationName("Radio - die Hits", "Radio"))
        assertFalse(TitleStabilizer.mentionsStationName("Coldplay - Yellow Rose", "Rose"))
        assertTrue(TitleStabilizer.mentionsStationName("Rose", "Rose"))
    }

    // --- hold bookkeeping ----------------------------------------------------------------

    @Test
    fun `hold check before the due time keeps waiting`() {
        val pending = TitleStabilizer.Pending(station, "", 1_000)
        val result = TitleStabilizer.onHoldExpired(pending, 3_000, station, stationName)
        assertEquals(Action.HoldUntil(46_000), result.action)
        val slogan = TitleStabilizer.Pending(station, "Jetzt Tickets sichern", 1_000)
        assertEquals(Action.HoldUntil(6_000), TitleStabilizer.onHoldExpired(slogan, 3_000, station, stationName).action)
        assertEquals(pending, result.pending)
    }

    @Test
    fun `pending value of another station is ignored`() {
        val pending = TitleStabilizer.Pending("other", "", 0)
        val expired = TitleStabilizer.onHoldExpired(pending, 10_000, station, stationName)
        assertEquals(Action.Keep, expired.action)
        assertNull(expired.pending)

        val offered = TitleStabilizer.offer("Queen - Bohemian Rhapsody", pending, "", 1_000, station, stationName)
        assertEquals(Action.HoldUntil(46_000), offered.action)
        assertEquals(station, offered.pending?.stationKey)
    }

    @Test
    fun `hold check without pending value keeps the title`() {
        assertEquals(Action.Keep, TitleStabilizer.onHoldExpired(null, 10_000, station, stationName).action)
    }

    @Test
    fun `custom hold time is used`() {
        val config = TitleStabilizer.Config(holdMs = 2_000, clearHoldMs = 10_000)
        val weak = TitleStabilizer.offer("Queen - Bohemian Rhapsody", null, "ab", 1_000, station, stationName, config)
        assertEquals(Action.HoldUntil(3_000), weak.action)
        val filler = TitleStabilizer.offer("Queen - Bohemian Rhapsody", null, "", 1_000, station, stationName, config)
        assertEquals(Action.HoldUntil(11_000), filler.action)
    }

    // --- Unicode ----------------------------------------------------------------------------

    @Test
    fun `unicode normalization treats composed and decomposed umlauts as equal`() {
        val composed = "Die Ärzte - Schrei nach Liebe"
        val decomposed = "Die A\u0308rzte - Schrei nach Liebe"
        assertEquals(TitleStabilizer.comparisonKey(composed), TitleStabilizer.comparisonKey(decomposed))
        assertEquals(Action.Keep, TitleStabilizer.offer(composed, null, decomposed, 0, station, stationName).action)
    }

    @Test
    fun `full width characters and dash variants compare like ascii`() {
        assertTrue(TitleStabilizer.isSameTitle("ＡＢＢＡ － Ｗａｔｅｒｌｏｏ", "ABBA - Waterloo"))
        assertTrue(TitleStabilizer.isSameTitle("ABBA — Waterloo", "ABBA - Waterloo"))
    }

    @Test
    fun `non latin titles work`() {
        assertTrue(TitleStabilizer.isSameTitle("宇多田ヒカル - First Love", "宇多田ヒカル - First Love "))
        assertFalse(TitleStabilizer.isSameTitle("宇多田ヒカル - First Love", "米津玄師 - Lemon"))
        assertTrue(TitleStabilizer.isSameTitle("Кино - Группа крови", "КИНО - ГРУППА КРОВИ"))
        val result = TitleStabilizer.offer("Кино - Группа крови", null, "Кино - Звезда по имени Солнце", 0, station, stationName)
        assertEquals(Action.Show("Кино - Звезда по имени Солнце"), result.action)
    }

    @Test
    fun `emoji are compared by code point`() {
        assertEquals(0.0, TitleStabilizer.normalizedDistance("🎵 Song", "🎵 Song"), 0.0)
        // one emoji swapped = one edit, not two UTF-16 units
        assertEquals(1.0 / 6, TitleStabilizer.normalizedDistance("🎵 Song", "🎶 Song"), 1e-9)
    }

    @Test
    fun `control characters and zero width spaces are removed for display`() {
        assertEquals("Queen - Bohemian Rhapsody", TitleStabilizer.cleanForDisplay("\u0000Queen -\u200B Bohemian\nRhapsody\uFEFF"))
        val result = TitleStabilizer.offer(null, null, "  ABBA\t-  Waterloo\r\n", 0, station, stationName)
        assertEquals(Action.Show("ABBA - Waterloo"), result.action)
    }

    @Test
    fun `turkish dotted i does not break comparison`() {
        assertTrue(TitleStabilizer.isSameTitle("TARKAN - ŞIMARIK", "Tarkan - Şımarık"))
    }

    // --- helpers ----------------------------------------------------------------------------

    @Test
    fun `distance edge cases`() {
        assertEquals(0.0, TitleStabilizer.normalizedDistance("", ""), 0.0)
        assertEquals(1.0, TitleStabilizer.normalizedDistance("", "abc"), 0.0)
        assertEquals(1.0 / 3, TitleStabilizer.normalizedDistance("abc", "abd"), 1e-9)
        assertFalse(TitleStabilizer.isSameTitle("", "abc"))
    }

    @Test
    fun `artist separator detection matches the player split`() {
        assertTrue(TitleStabilizer.hasArtistSeparator("A - B"))
        assertTrue(TitleStabilizer.hasArtistSeparator("A – B"))
        assertTrue(TitleStabilizer.hasArtistSeparator("A | B"))
        assertFalse(TitleStabilizer.hasArtistSeparator("A-B"))
        assertFalse(TitleStabilizer.hasArtistSeparator("Hits"))
    }

    private fun assertNotNullHold(sim: Simulator) {
        assertTrue("expected a pending hold", sim.holdUntil != null && sim.pending != null)
    }
}
