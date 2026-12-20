// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.voice

import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.voice.VoiceStationRanker.Source
import de.darksoon.radiowave.core.model.voice.VoiceStationRanker.UserContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceStationRankerTest {

    private fun station(
        name: String,
        uuid: String = name.lowercase().replace(' ', '-'),
        country: String? = "DE",
        clicks: Int = 0,
        language: String? = null,
        tags: List<String> = emptyList(),
        url: String = "https://stream.example/$uuid",
    ) = Station(
        uuid = uuid,
        name = name,
        streamUrl = url,
        countryCode = country,
        clickCount = clicks,
        language = language,
        tags = tags,
    )

    private val germany = UserContext(countryCode = "DE", languageNames = setOf("german", "deutsch", "de"))

    // --- local tiers -----------------------------------------------------------------

    @Test
    fun `exact favourite wins`() {
        val favorites = listOf(station("SWR1"), station("SWR3"), station("1LIVE"))
        val match = VoiceStationRanker.pickLocal("SWR drei", favorites, emptyList(), emptyList())
        assertEquals("SWR3", match?.station?.name)
        assertEquals(Source.FAVORITE, match?.source)
    }

    @Test
    fun `an exact recent station beats a similar favourite`() {
        val favorites = listOf(station("Antenne Bayern"))
        val recents = listOf(station("Antenne"))
        val match = VoiceStationRanker.pickStation("Antenne", favorites, recents, emptyList(), emptyList(), germany)
        assertEquals("Antenne", match?.station?.name)
        assertEquals(Source.RECENT, match?.source)
    }

    @Test
    fun `among exact names the favourite comes first`() {
        val favorites = listOf(station("Antenne", uuid = "fav"))
        val recents = listOf(station("ANTENNE", uuid = "recent"))
        val match = VoiceStationRanker.pickLocalExact("Antenne", favorites, recents, emptyList())
        assertEquals("fav", match?.station?.uuid)
        assertEquals(Source.FAVORITE, match?.source)
    }

    @Test
    fun `only exact names count in the first step`() {
        val favorites = listOf(station("Deutschlandfunk Kultur"), station("SWR3"), station("WDR 2"))
        assertNull(VoiceStationRanker.pickLocalExact("Deutschlandfunk", favorites, emptyList(), emptyList()))
        assertNull(VoiceStationRanker.pickLocalExact("SWR", favorites, emptyList(), emptyList()))
        assertNull(VoiceStationRanker.pickLocalExact("WDR", favorites, emptyList(), emptyList()))
        assertEquals("SWR3", VoiceStationRanker.pickLocalExact("SWR drei", favorites, emptyList(), emptyList())?.station?.name)
        // Filler words don't make a name inexact: "Radio Bob" = "BOB".
        assertEquals("BOB", VoiceStationRanker.pickLocalExact("Radio Bob", listOf(station("BOB")), emptyList(), emptyList())?.station?.name)
    }

    @Test
    fun `exact directory name beats a similar favourite - Deutschlandfunk`() {
        val favorites = listOf(station("Deutschlandfunk Kultur"))
        val directory = listOf(station("Deutschlandfunk Kultur", uuid = "dir-kultur", clicks = 9_000), station("Deutschlandfunk", uuid = "dir-dlf", clicks = 8_000))
        val match = VoiceStationRanker.pickStation("Deutschlandfunk", favorites, emptyList(), emptyList(), directory, germany)
        assertEquals("dir-dlf", match?.station?.uuid)
        assertEquals(Source.DIRECTORY, match?.source)
    }

    @Test
    fun `exact directory name beats a similar favourite - SWR`() {
        val favorites = listOf(station("SWR3"))
        val directory = listOf(station("SWR3", uuid = "dir-swr3", clicks = 50_000), station("SWR", uuid = "dir-swr", clicks = 100))
        val match = VoiceStationRanker.pickStation("SWR", favorites, emptyList(), emptyList(), directory, germany)
        assertEquals("dir-swr", match?.station?.uuid)
    }

    @Test
    fun `exact directory name beats a similar favourite - WDR`() {
        val favorites = listOf(station("WDR 2"), station("WDR 4"))
        val directory = listOf(station("WDR 2", uuid = "dir-wdr2", clicks = 40_000), station("WDR", uuid = "dir-wdr", clicks = 300))
        val match = VoiceStationRanker.pickStation("WDR", favorites, emptyList(), emptyList(), directory, germany)
        assertEquals("dir-wdr", match?.station?.uuid)
    }

    @Test
    fun `without an exact name anywhere the similar favourite still wins over the directory`() {
        val favorites = listOf(station("SWR3"))
        val directory = listOf(station("SWR1 Baden-Württemberg", clicks = 90_000), station("SWR3", uuid = "dir-swr3", clicks = 50_000))
        val match = VoiceStationRanker.pickStation("SWR", favorites, emptyList(), emptyList(), directory, germany)
        assertEquals(Source.FAVORITE, match?.source)
        assertEquals("SWR3", match?.station?.name)
    }

    @Test
    fun `an exact favourite never waits for the directory decision`() {
        val favorites = listOf(station("Deutschlandfunk", uuid = "fav-dlf"))
        val directory = listOf(station("Deutschlandfunk", uuid = "dir-dlf", clicks = 100_000))
        assertEquals("fav-dlf", VoiceStationRanker.pickStation("Deutschlandfunk", favorites, emptyList(), emptyList(), directory, germany)?.station?.uuid)
    }

    @Test
    fun `recent station before own station`() {
        val recents = listOf(station("Radio Bob"))
        val custom = listOf(station("Radio Bob", uuid = "custom-bob"))
        val match = VoiceStationRanker.pickLocal("Bob", emptyList(), recents, custom)
        assertEquals(Source.RECENT, match?.source)
    }

    @Test
    fun `own stations are searched last among local lists`() {
        val custom = listOf(station("Mein Webradio Jazz", uuid = "custom-1"))
        val match = VoiceStationRanker.pickLocal("Mein Webradio Jazz", listOf(station("1LIVE")), emptyList(), custom)
        assertEquals(Source.CUSTOM, match?.source)
    }

    @Test
    fun `best score within a list, ties keep the user's order`() {
        val favorites = listOf(station("Deutschlandfunk Kultur"), station("Deutschlandfunk"), station("Deutschlandfunk Nova"))
        assertEquals("Deutschlandfunk", VoiceStationRanker.pickLocal("Deutschlandfunk", favorites, emptyList(), emptyList())?.station?.name)

        val twins = listOf(station("Bayern 3", uuid = "a"), station("BAYERN 3", uuid = "b"))
        assertEquals("a", VoiceStationRanker.pickLocal("Bayern drei", twins, emptyList(), emptyList())?.station?.uuid)
    }

    @Test
    fun `numbers keep similar stations apart`() {
        val favorites = listOf(station("Bayern 1"), station("BAYERN 3"), station("WDR 2"), station("WDR 4"))
        assertEquals("BAYERN 3", VoiceStationRanker.pickLocal("Bayern drei", favorites, emptyList(), emptyList())?.station?.name)
        assertEquals("WDR 4", VoiceStationRanker.pickLocal("WDR vier", favorites, emptyList(), emptyList())?.station?.name)
        assertNull(VoiceStationRanker.pickLocal("Bayern 2", favorites, emptyList(), emptyList()))
    }

    @Test
    fun `eins live finds 1LIVE, radio eins does not`() {
        val favorites = listOf(station("1LIVE"), station("WDR 2"))
        assertEquals("1LIVE", VoiceStationRanker.pickLocal("eins live", favorites, emptyList(), emptyList())?.station?.name)
        assertNull(VoiceStationRanker.pickLocal("radio eins", favorites, emptyList(), emptyList()))
    }

    @Test
    fun `no close local match leaves the decision to the directory`() {
        val favorites = listOf(station("1LIVE"), station("SWR3"))
        assertNull(VoiceStationRanker.pickLocal("Rock Antenne", favorites, emptyList(), emptyList()))
        assertNull(VoiceStationRanker.pickLocal("", favorites, emptyList(), emptyList()))
    }

    @Test
    fun `stations without stream are skipped`() {
        val favorites = listOf(station("SWR3", url = ""), station("SWR3", uuid = "ok"))
        assertEquals("ok", VoiceStationRanker.pickLocal("SWR3", favorites, emptyList(), emptyList())?.station?.uuid)
    }

    // --- directory -------------------------------------------------------------------

    @Test
    fun `directory ranking prefers the exact name over popularity`() {
        val results = listOf(
            station("1LIVE diggi", clicks = 90_000),
            station("1LIVE", clicks = 500),
            station("1LIVE Fiehe", clicks = 20_000),
        )
        assertEquals("1LIVE", VoiceStationRanker.pickRemote("eins live", results, germany)?.station?.name)
    }

    @Test
    fun `directory ranking uses country and popularity for similar names`() {
        val results = listOf(
            station("Antenne", uuid = "at", country = "AT", clicks = 300),
            station("Antenne", uuid = "de", country = "DE", clicks = 300),
        )
        assertEquals("de", VoiceStationRanker.pickRemote("Antenne", results, germany)?.station?.uuid)

        val popular = listOf(
            station("Radio Hamburg", uuid = "small", clicks = 3),
            station("Radio Hamburg", uuid = "big", clicks = 40_000),
        )
        assertEquals("big", VoiceStationRanker.pickRemote("Radio Hamburg", popular, germany)?.station?.uuid)
    }

    @Test
    fun `directory ranking uses the language when country is equal`() {
        val results = listOf(
            station("Radio Swiss Pop", uuid = "fr", country = "CH", language = "french"),
            station("Radio Swiss Pop", uuid = "de", country = "CH", language = "german,swiss german"),
        )
        assertEquals("de", VoiceStationRanker.pickRemote("Radio Swiss Pop", results, germany)?.station?.uuid)
    }

    @Test
    fun `directory results with unrelated names are ignored`() {
        val results = listOf(station("Klassik Radio", clicks = 100_000))
        assertNull(VoiceStationRanker.pickRemote("Rock Antenne", results, germany))
    }

    @Test
    fun `directory search terms cover spoken numbers and joined spelling`() {
        assertEquals(listOf("eins live", "1 live", "1live"), VoiceStationRanker.directoryQueries("eins live"))
        assertEquals(listOf("SWR3", "swr 3"), VoiceStationRanker.directoryQueries("SWR3"))
        assertEquals(emptyList<String>(), VoiceStationRanker.directoryQueries("  "))
        assertTrue(VoiceStationRanker.directoryQueries("Radio Fritz").contains("fritz"))
    }

    // --- genre ------------------------------------------------------------------------

    @Test
    fun `genre prefers a tagged favourite, then a tagged recent`() {
        val favorites = listOf(station("1LIVE", tags = listOf("pop")), station("Jazz Radio Berlin", tags = listOf("jazz", "smooth jazz")))
        val recents = listOf(station("WDR 3", tags = listOf("classical", "jazz")))
        assertEquals("Jazz Radio Berlin", VoiceStationRanker.pickLocalGenre("Jazz", favorites, recents)?.station?.name)
        assertEquals("WDR 3", VoiceStationRanker.pickLocalGenre("classical", favorites, recents)?.station?.name)
        assertNull(VoiceStationRanker.pickLocalGenre("techno", favorites, recents))
    }

    @Test
    fun `a multi word tag contains the genre`() {
        val favorites = listOf(station("Rock Antenne", tags = listOf("classic rock", "hard rock")))
        assertEquals("Rock Antenne", VoiceStationRanker.pickLocalGenre("Rock", favorites, emptyList())?.station?.name)
    }

    @Test
    fun `genre from the directory prefers popular stations in the user's country`() {
        val results = listOf(
            station("Jazz FM UK", uuid = "uk", country = "GB", clicks = 50_000),
            station("Jazz Radio DE", uuid = "de", country = "DE", clicks = 20_000),
            station("Tiny Jazz", uuid = "tiny", country = "DE", clicks = 2),
        )
        assertEquals("de", VoiceStationRanker.pickGenre(results, germany)?.station?.uuid)
        assertEquals("uk", VoiceStationRanker.pickGenre(results, UserContext.NONE)?.station?.uuid)
        assertNull(VoiceStationRanker.pickGenre(emptyList(), germany))
    }

    // --- last station -----------------------------------------------------------------

    @Test
    fun `empty request plays the last station with full details`() {
        val last = Station(uuid = "swr3", name = "SWR3", streamUrl = "https://stream.example/swr3", isCustom = true)
        val recentCopy = station("SWR3", uuid = "swr3", tags = listOf("pop"))
        val match = VoiceStationRanker.pickLast(last, listOf(recentCopy), emptyList())
        assertEquals(Source.LAST_STATION, match?.source)
        assertEquals(listOf("pop"), match?.station?.tags)
    }

    @Test
    fun `without a last station the newest recent, then the first favourite`() {
        assertEquals("r1", VoiceStationRanker.pickLast(null, listOf(station("R1", uuid = "r1")), listOf(station("F1", uuid = "f1")))?.station?.uuid)
        assertEquals("f1", VoiceStationRanker.pickLast(null, emptyList(), listOf(station("F1", uuid = "f1")))?.station?.uuid)
        assertNull(VoiceStationRanker.pickLast(null, emptyList(), emptyList()))
    }

    @Test
    fun `popularity grows on a log scale`() {
        assertEquals(0.0, VoiceStationRanker.popularity(station("a", clicks = 0)), 0.0001)
        assertTrue(VoiceStationRanker.popularity(station("a", clicks = 1_000)) > VoiceStationRanker.popularity(station("a", clicks = 10)))
        assertEquals(1.0, VoiceStationRanker.popularity(station("a", clicks = 10_000_000)), 0.0001)
    }
}
