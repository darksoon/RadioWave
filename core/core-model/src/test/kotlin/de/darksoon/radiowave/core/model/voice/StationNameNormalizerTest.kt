// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class StationNameNormalizerTest {

    private fun compact(value: String) = StationNameNormalizer.analyze(value).compact
    private fun core(value: String) = StationNameNormalizer.analyze(value).core

    @Test
    fun `umlauts, sharp s and accents are spelled out`() {
        assertEquals("hitradiooe3", compact("Hitradio Ö3"))
        assertEquals("radiofuenf", StationNameNormalizer.normalize("Radio Fünf").replace(" ", ""))
        assertEquals("grosse freiheit", StationNameNormalizer.normalize("Große Freiheit"))
        assertEquals("radio nrj cafe", StationNameNormalizer.normalize("Radio NRJ Café"))
    }

    @Test
    fun `case, punctuation and spaces don't matter`() {
        assertEquals(compact("SWR3"), compact("S W R 3"))
        assertEquals(compact("SWR3"), compact("swr 3"))
        assertEquals(compact("N-JOY"), compact("n joy"))
        assertEquals(compact("RADIO BOB!"), compact("Radio Bob"))
        assertEquals(compact("104.6 RTL"), compact("104,6 rtl"))
    }

    @Test
    fun `number words become digits`() {
        assertEquals("1live", compact("Eins Live"))
        assertEquals("1live", compact("1LIVE"))
        assertEquals("1live", compact("One Live"))
        assertEquals("swr3", compact("SWR drei"))
        assertEquals("bayern3", compact("Bayern Drei"))
        assertEquals("ndr2", compact("NDR zwei"))
        assertEquals("bremen4", compact("Bremen Vier"))
        assertEquals("radio5", compact("Radio Fünf"))
        assertEquals("hr1", compact("hr eins"))
    }

    @Test
    fun `number words glued to a name are split`() {
        assertEquals("1live", compact("einslive"))
        assertEquals("radio1", compact("radioeins"))
        assertEquals("bremen4", compact("bremenvier"))
        assertEquals(listOf("radio", "1"), StationNameNormalizer.analyze("radioeins").tokens)
    }

    @Test
    fun `ordinary words that contain a number word stay whole`() {
        assertEquals("nacht", compact("Nacht"))
        assertEquals("dreist", compact("dreist"))
        assertEquals("phone", compact("Phone"))
    }

    @Test
    fun `compound splitting is applied to both sides alike`() {
        // "Einstein" becomes "1 tein" — harmless, because a query is analysed the same way.
        assertEquals(compact("Einstein"), compact("einstein"))
    }

    @Test
    fun `letters and digits are separate tokens but join again in the compact form`() {
        val analyzed = StationNameNormalizer.analyze("1LIVE diggi")
        assertEquals(listOf("1", "live", "diggi"), analyzed.tokens)
        assertEquals("1livediggi", analyzed.compact)
    }

    @Test
    fun `filler words are dropped from the core form only`() {
        assertEquals("bob", core("Radio Bob"))
        assertEquals("radiobob", compact("Radio Bob"))
        assertEquals("jam", core("JAM FM"))
        assertEquals("rockantenne", core("Rock Antenne"))
        assertEquals("", core("Radio"))
    }

    @Test
    fun `digit groups keep numbers apart`() {
        assertEquals("1", StationNameNormalizer.analyze("Bayern 1").digits)
        assertEquals("3", StationNameNormalizer.analyze("Bayern drei").digits)
        assertEquals("104|6", StationNameNormalizer.analyze("104.6 RTL").digits)
        assertNotEquals(
            StationNameNormalizer.analyze("WDR 2").digits,
            StationNameNormalizer.analyze("WDR 4").digits,
        )
    }

    @Test
    fun `edit distance counts swaps as one`() {
        assertEquals(0, StationNameNormalizer.editDistance("antenne", "antenne"))
        assertEquals(1, StationNameNormalizer.editDistance("antenne", "antene"))
        assertEquals(1, StationNameNormalizer.editDistance("fritz", "frtiz"))
        assertEquals(2, StationNameNormalizer.editDistance("deutschlandfunk", "deutshclandfnk"))
        assertEquals(4, StationNameNormalizer.editDistance("", "jazz"))
    }
}
