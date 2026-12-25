// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.search

import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.search.StationSearchRanker.Tier
import de.darksoon.radiowave.core.model.voice.VoiceStationRanker.UserContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StationSearchRankerTest {

    private fun station(name: String, clicks: Int = 0, country: String? = null, tags: List<String> = emptyList()) =
        Station(
            uuid = "$name|$clicks|$country",
            name = name,
            streamUrl = "https://example.test/x",
            countryCode = country,
            tags = tags,
            clickCount = clicks,
        )

    private fun rank(query: String, vararg stations: Station, category: SearchCategory? = null) =
        StationSearchRanker.rank(query, stations.toList(), category).map { it.station.name }

    private fun tier(query: String, name: String) = StationSearchRanker.rank(query, listOf(station(name))).firstOrNull()?.tier

    @Test fun `name match decides before popularity, country and recently played`() {
        val stations = listOf(
            station("Best of Hardbase Classics", clicks = 90_000, country = "DE"),
            station("Megahardbase", clicks = 100_000, country = "DE"),
            station("Hardbase Club", clicks = 50_000, country = "DE"),
            station("HardBase.FM", clicks = 3, country = "NL"),
            station("Hardbase", clicks = 0),
        )
        val ranked = StationSearchRanker.rank(
            "hardbase",
            stations,
            user = UserContext("DE", emptySet()),
            recentIds = setOf(stations[1].uuid),
        )
        assertEquals(
            listOf("Hardbase", "HardBase.FM", "Hardbase Club", "Best of Hardbase Classics", "Megahardbase"),
            ranked.map { it.station.name },
        )
        assertEquals(
            listOf(Tier.EXACT, Tier.EXACT_WITHOUT_FILLER, Tier.NAME_START, Tier.WORD_START, Tier.CONTAINS),
            ranked.map { it.tier },
        )
    }

    @Test fun `within a tier popularity and country decide`() {
        assertEquals(
            listOf("Rock Antenne", "Rock Bremen"),
            rank("rock", station("Rock Bremen", clicks = 5), station("Rock Antenne", clicks = 5_000)),
        )
        val ranked = StationSearchRanker.rank(
            "rock",
            listOf(station("Rock A", clicks = 10, country = "US"), station("Rock B", clicks = 10, country = "DE")),
            user = UserContext("DE", emptySet()),
        )
        assertEquals("Rock B", ranked.first().station.name)
    }

    @Test fun `spelling variants find HardBase FM`() {
        for (query in listOf("hardbase", "Hard Base", "hardbase fm", "HARDBASE.FM")) {
            val tier = tier(query, "HardBase.FM")
            assertTrue("$query: $tier", tier != null && tier <= Tier.EXACT_WITHOUT_FILLER)
        }
        // Still typing.
        assertEquals(Tier.NAME_START, tier("hardb", "HardBase.FM"))
        assertEquals(Tier.NAME_START, tier("hard b", "HardBase.FM"))
        // The quality suffix is no part of the name.
        assertEquals(Tier.EXACT_WITHOUT_FILLER, tier("hardbase", "HardBase.FM - AAC HD 256k - High Definition"))
    }

    @Test fun `typos are found, also in an unfinished word`() {
        for (query in listOf("harbase", "hadrbase", "hardbsae", "harbas", "hardbace fm")) {
            assertEquals(query, Tier.SIMILAR, tier(query, "HardBase.FM"))
        }
        assertNull(tier("harbase", "Radio Paradise"))
        assertNull(tier("harbase", "Harbour Light Radio"))
    }

    @Test fun `similar names are only listed when nothing fits better`() {
        val hardbass = station("Hardbass Radio", clicks = 9_000)
        assertEquals(listOf("HardBase.FM"), rank("hardbase", hardbass, station("HardBase.FM")))
        assertEquals(listOf("Hardbass Radio"), rank("hardbase", hardbass))
    }

    @Test fun `fewer slips rank higher`() {
        assertEquals("Technobase", rank("tecknobase", station("Trancebase", 9_000), station("Technobase")).first())
    }

    @Test fun `umlauts match in every spelling`() {
        for (query in listOf("Österreich", "osterreich", "oesterreich")) {
            assertEquals(query, Tier.WORD_START, tier(query, "Radio Österreich 1"))
        }
        assertEquals(Tier.WORD_START, tier("münchen", "Antenne Muenchen"))
    }

    @Test fun `number words and digits are the same`() {
        for (query in listOf("1live", "1 live", "eins live", "einslive")) {
            assertEquals(query, Tier.EXACT, tier(query, "1LIVE"))
        }
        assertEquals(Tier.EXACT, tier("swr drei", "SWR3"))
        // "eins" is not the beginning of 100, but a typed 10 is one of 104.
        assertNull(tier("eins", "100 Hits"))
        assertEquals(Tier.NAME_START, tier("10", "104.6 RTL"))
        assertNull(tier("wdr 2", "WDR 4"))
    }

    @Test fun `words may come in any order and names in other scripts work`() {
        assertEquals(Tier.CONTAINS, tier("bayern antenne", "Antenne Bayern"))
        assertEquals(Tier.WORD_START, tier("рекорд", "Радио Рекорд"))
        assertEquals(Tier.CONTAINS, tier("!", "Radio BOB!"))
    }

    @Test fun `short parts do not match across words`() {
        assertNull(tier("ob", "Radio Brocken"))
        assertEquals(Tier.CONTAINS, tier("ck", "Radio Brocken"))
    }

    @Test fun `a genre or country also finds stations that do not carry it in the name`() {
        val tagged = station("TechnoBase.FM", clicks = 5_000, tags = listOf("hardstyle", "techno"))
        val named = station("Hardstyle Radio")
        val other = station("Klassik Radio", clicks = 9_000, tags = listOf("classical"))
        assertEquals(
            listOf("Hardstyle Radio", "TechnoBase.FM"),
            rank("Hardstyle", other, tagged, named, category = SearchCategory.of("Hardstyle")),
        )
        assertEquals(
            listOf("Radio Österreich", "Kronehit"),
            rank(
                "Österreich",
                station("Kronehit", clicks = 800, country = "AT"),
                station("Radio Österreich"),
                other,
                category = SearchCategory.of("Österreich"),
            ),
        )
    }

    @Test fun `a blank query keeps everything by popularity`() {
        assertEquals(listOf("B", "A"), rank(" ", station("A", 1), station("B", 1_000)))
    }

    @Test fun `a genre is a whole word of a tag in any usual spelling`() {
        fun has(tag: String, vararg own: String) = station("x", tags = own.toList()).hasTag(tag)
        assertFalse(has("ska", "polska", "alaska", "muzyka polska"))
        assertTrue(has("ska", "Ska"))
        assertTrue(has("ska", "ska-punk"))
        assertTrue(has("rock", "classic rock"))
        assertTrue(has("hip hop", "hip-hop") && has("hip hop", "hiphop"))
        assertTrue(has("chill", "chillout") && has("80s", "1980s") && has("rnb", "r&b"))
        assertFalse(has("hip hop", "hop"))
        assertTrue(has("schlager", "schlager"))
        assertTrue(listOf("chill", "80s", "rnb", "drum and bass").all { tagSpellings(it).size <= MAX_TAG_SPELLINGS })
    }

    @Test fun `known popular stations rank first among stored ones without clicks`() {
        val stations = listOf(station("Rock A"), station("Rock B"))
        val ranked = StationSearchRanker.rank("rock", stations, popularIds = setOf(stations[1].uuid))
        assertEquals(listOf("Rock B", "Rock A"), ranked.map { it.station.name })
    }

    @Test fun `ranking can be cancelled in between`() {
        var checked = 0
        assertThrows(IllegalStateException::class.java) {
            StationSearchRanker.rank("rock", (1..100).map { station("Rock $it") }, checkCancelled = {
                if (++checked == 3) throw IllegalStateException("cancelled")
            })
        }
        assertEquals(3, checked)
    }

    @Test fun `category words in German and English`() {
        assertEquals(SearchCategory(tag = "hardstyle"), SearchCategory.of("Hardstyle"))
        assertEquals(SearchCategory(tag = "classical"), SearchCategory.of("klassik"))
        assertEquals(SearchCategory(tag = "hip hop"), SearchCategory.of("Hip-Hop"))
        assertEquals(SearchCategory(tag = "80s"), SearchCategory.of("80er"))
        for (name in listOf("Österreich", "osterreich", "Austria")) {
            assertEquals(name, SearchCategory(countryCode = "AT"), SearchCategory.of(name))
        }
        assertEquals(SearchCategory(countryCode = "DE"), SearchCategory.of("deutschland"))
        assertEquals(SearchCategory(countryCode = "US"), SearchCategory.of("USA"))
        assertNull(SearchCategory.of("hardbase"))
        assertNull(SearchCategory.of(""))
    }
}
