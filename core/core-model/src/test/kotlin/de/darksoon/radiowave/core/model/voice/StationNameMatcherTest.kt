// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StationNameMatcherTest {

    private fun score(query: String, name: String) = StationNameMatcher.score(query, name)

    private fun assertExact(query: String, name: String) =
        assertEquals("'$query' vs '$name'", 1.0, score(query, name), 0.0001)

    private fun assertClose(query: String, name: String) {
        val value = score(query, name)
        assertTrue("'$query' vs '$name' should be a close match, was $value", value >= VoiceStationRanker.LOCAL_MIN_SCORE)
    }

    private fun assertNoLocalMatch(query: String, name: String) {
        val value = score(query, name)
        assertTrue("'$query' vs '$name' must not be a close match, was $value", value < VoiceStationRanker.LOCAL_MIN_SCORE)
    }

    @Test
    fun `spoken numbers match the station's digits`() {
        assertExact("eins live", "1LIVE")
        assertExact("einslive", "1LIVE")
        assertExact("1 Live", "1LIVE")
        assertExact("SWR drei", "SWR3")
        assertExact("S W R 3", "SWR3")
        assertExact("Bayern drei", "BAYERN 3")
        assertExact("NDR zwei", "NDR 2")
        assertExact("hr drei", "hr3")
        assertExact("Bremen vier", "Bremen Vier")
        assertExact("radio eins", "radioeins")
        assertExact("Radio Fünf", "Radio 5")
    }

    @Test
    fun `different numbers never match`() {
        assertNoLocalMatch("SWR1", "SWR3")
        assertNoLocalMatch("Bayern drei", "Bayern 1")
        assertNoLocalMatch("WDR zwei", "WDR 4")
        assertNoLocalMatch("hr drei", "hr1")
        assertNoLocalMatch("NDR 1", "NDR 2")
    }

    @Test
    fun `radio eins is not 1LIVE`() {
        assertNoLocalMatch("radio eins", "1LIVE")
        assertNoLocalMatch("Radio Eins", "1LIVE diggi")
    }

    @Test
    fun `case, umlauts, punctuation and spaces are ignored`() {
        assertExact("rock antenne", "ROCK ANTENNE")
        assertExact("Rockantenne", "ROCK ANTENNE")
        assertExact("Klassikradio", "Klassik Radio")
        assertExact("n joy", "N-JOY")
        assertExact("Radio Bob", "RADIO BOB!")
        assertExact("oe drei", "Ö3")
        assertExact("Delta Radio", "delta radio")
    }

    @Test
    fun `filler words like Radio and FM may be left out`() {
        assertEquals(StationNameMatcher.EXACT_WITHOUT_FILLER, score("Bob", "RADIO BOB!"), 0.0001)
        assertEquals(StationNameMatcher.EXACT_WITHOUT_FILLER, score("Jam", "JAM FM"), 0.0001)
        assertEquals(StationNameMatcher.EXACT_WITHOUT_FILLER, score("Jazz", "Jazz Radio"), 0.0001)
        assertClose("Kiss FM", "98.8 KISS FM Berlin")
    }

    @Test
    fun `a filler word the name lacks is not ignored`() {
        // "Radio Hamburg" is its own station, not "Hamburg Zwei".
        assertNoLocalMatch("Radio Hamburg", "Hamburg Zwei")
        assertExact("Radio Hamburg", "Radio Hamburg")
    }

    @Test
    fun `the start of a longer name is a close match`() {
        assertClose("Antenne", "Antenne Bayern")
        assertClose("Bayern", "Bayern 3")
        assertClose("Fritz", "Fritz vom rbb")
        assertClose("NDR 2", "NDR 2 Niedersachsen")
        assertClose("WDR zwei", "WDR 2 Rheinland")
        assertClose("sunshine live", "sunshine live - Die 90er")
        assertClose("Energy", "ENERGY Hamburg")
        assertTrue(score("Deutschlandfunk", "Deutschlandfunk") > score("Deutschlandfunk", "Deutschlandfunk Kultur"))
    }

    @Test
    fun `a longer query than the name is only a weak match`() {
        assertNoLocalMatch("Deutschlandfunk Kultur", "Deutschlandfunk")
        assertTrue(score("Deutschlandfunk Kultur", "Deutschlandfunk") >= VoiceStationRanker.REMOTE_MIN_SCORE)
    }

    @Test
    fun `small typos are tolerated`() {
        assertClose("Antene Bayern", "ANTENNE BAYERN")
        assertClose("Deutschlandfnk", "Deutschlandfunk")
        assertClose("Eins Life", "1LIVE")
        assertClose("Frtiz", "Fritz")
    }

    @Test
    fun `the station inside a longer name`() {
        assertClose("Ö3", "Hitradio Ö3")
        assertClose("Ö drei", "Hitradio Ö3")
    }

    @Test
    fun `unrelated names score low`() {
        assertNoLocalMatch("Jazz", "Antenne Bayern")
        assertNoLocalMatch("Energy Bremen", "ENERGY Hamburg")
        assertNoLocalMatch("SWR3", "NDR 2")
        assertEquals(0.0, score("", "SWR3"), 0.0)
        assertEquals(0.0, score("SWR3", ""), 0.0)
    }

    @Test
    fun `exact beats prefix beats typo`() {
        val exact = score("Bayern 3", "BAYERN 3")
        val prefix = score("Bayern 3", "Bayern 3 Hits")
        assertTrue(exact > prefix)
        assertTrue(prefix >= VoiceStationRanker.LOCAL_MIN_SCORE)
    }
}
