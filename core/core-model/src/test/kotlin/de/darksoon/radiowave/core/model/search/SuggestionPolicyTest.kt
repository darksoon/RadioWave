// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.model.search

import de.darksoon.radiowave.core.model.Station
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Names and tags as they are in the Radio Browser directory. */
class SuggestionPolicyTest {
    private fun station(name: String, vararg tags: String) =
        Station(uuid = name, name = name, streamUrl = "https://example.test/s", tags = tags.toList())

    @Test fun `adult stations are recognized by name or tag`() {
        val adult = listOf(
            station("EROTICA LOUNGE", "ambient", "chillout"),
            station("Radio Caprice - Erotic", "chill"),
            station("Sex Sound Radio", "asmr"),
            station("RauteMusik Sex"),
            station("Hentai Radio", "germany"),
            station("Шура Каретный 18+ Радио", "music"),
            station("Night Radio", "Érotique"),
            station("Night Radio", "erotic music"),
            station("Night Radio", "nsfw"),
            station("Night Radio", "sex"),
            station("Night Radio", "18+"),
        )
        assertEquals(emptyList<Station>(), adult.filterNot(SuggestionPolicy::isAdult))
    }

    @Test fun `harmless stations are left alone`() {
        val harmless = listOf(
            station("Beam FM - Adult Hits", "adult", "adult hits"),
            station("BBC Radio 2", "adult contemporary"),
            station("Adulta Fm", "adulta"),
            station("BBC Essex", "essex"),
            station("Heart Sussex"),
            station("RMF MAXXX"),
            station("XXXLutz Radio"),
            station("XXX80s", "1980s"),
            station("Eroticos FM", "greece"),
            station("The Sex Pistols", "the sex pistols"),
            station("DrGnu - Metal 1", "punk rock (e.g. the sex pistols)"),
            station("KISS FM Sextime"),
            station("Hot 97"),
            station("Club Gay Radio", "gay club"),
            station("INTERGALACTIC FM - Disco Fetish"),
            station("Radio 18", "18"),
            station("Hits 2018+"),
            station("101 SMOOTH JAZZ", "smooth jazz"),
        )
        assertEquals(emptyList<Station>(), harmless.filter(SuggestionPolicy::isAdult))
    }

    @Test fun `a listed logo is hidden by its host only`() {
        assertTrue(SuggestionPolicy.isHiddenLogo("http://101smoothjazz.com/favicon.ico"))
        assertTrue(SuggestionPolicy.isHiddenLogo("https://www.101SmoothJazz.com"))
        assertFalse(SuggestionPolicy.isHiddenLogo("https://example.test/?from=101smoothjazz.com"))
        assertFalse(SuggestionPolicy.isHiddenLogo("https://not101smoothjazz.com/a.png"))
        assertFalse(SuggestionPolicy.isHiddenLogo(""))
    }
}
