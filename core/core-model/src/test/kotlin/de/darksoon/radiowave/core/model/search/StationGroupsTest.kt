// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.search

import de.darksoon.radiowave.core.model.Station
import org.junit.Assert.assertEquals
import org.junit.Test

class StationGroupsTest {

    private fun station(
        uuid: String,
        name: String,
        stream: String,
        homepage: String? = null,
        bitrate: Int = 128,
        country: String? = "DE",
    ) = Station(
        uuid = uuid,
        name = name,
        streamUrl = stream,
        homepageUrl = homepage,
        bitrate = bitrate,
        countryCode = country,
    )

    private fun groups(vararg stations: Station, favorites: Set<String> = emptySet()) =
        groupStationVariants(stations.toList(), favorites).map { group -> group.variants.map { it.uuid } }

    // The three real entries of the directory.
    private val hd = station(
        "hd", "HardBase.FM - AAC HD 256k - High Definition",
        "http://listen.hardbase.fm/tunein-aac-hd-pls", "https://www.hardbase.fm/", bitrate = 256,
    )
    private val mp3 = station("mp3", "HardBase.FM", "http://mp3.stream.tb-group.fm/hb.mp3?", "https://hardbase.fm/", bitrate = 192)
    private val noHomepage = station("aac", "Hardbase.fm", "https://listener2.aachd.tb-group.fm/hb-hd.aac", bitrate = 256)

    @Test fun `the three HardBase entries become one line, whatever their order`() {
        for (order in listOf(listOf(hd, mp3, noHomepage), listOf(noHomepage, hd, mp3), listOf(hd, noHomepage, mp3))) {
            val groups = groupStationVariants(order)
            assertEquals(1, groups.size)
            assertEquals(setOf("hd", "mp3", "aac"), groups.single().variants.map { it.uuid }.toSet())
            // https first, and a clean name.
            assertEquals("aac", groups.single().preferred.uuid)
            assertEquals("hardbase.fm", groups.single().displayName.lowercase())
        }
        assertEquals("HardBase.FM", groupStationVariants(listOf(hd, mp3)).single().displayName)
    }

    @Test fun `a favourite stays the preferred stream`() {
        assertEquals("mp3", groupStationVariants(listOf(hd, mp3, noHomepage), setOf("mp3")).single().preferred.uuid)
    }

    @Test fun `own domains with different spellings belong together`() {
        assertEquals(
            listOf(listOf("a", "b")),
            groups(
                station("a", "1LIVE", "https://wdr-1live-live.icecastssl.wdr.de/x", "https://einslive.de/"),
                station("b", "1LIVE", "https://wdr-radio.ard-mcdn.de/y", "https://1live.de/", bitrate = 102),
            ),
        )
    }

    @Test fun `same name alone is not the same station`() {
        assertEquals(
            listOf(listOf("a"), listOf("b"), listOf("c")),
            groups(
                station("a", "Radio Star", "https://one.example/a", "https://radio-star-nord.example"),
                station("b", "Radio Star", "https://two.example.org/b", "https://starradio.example.org"),
                station("c", "Radio Star", "https://one.example/c", "https://autre.example", country = "FR"),
            ),
        )
        assertEquals(
            "shared hosting proves nothing",
            2,
            groups(
                station("a", "Radio Star", "https://a.streamtheworld.com/a"),
                station("b", "Radio Star", "https://b.streamtheworld.com/b"),
            ).size,
        )
    }

    @Test fun `different programmes of one broadcaster stay apart and keep their order`() {
        assertEquals(
            listOf(listOf("2"), listOf("4"), listOf("2b")),
            groups(
                station("2", "WDR 2", "https://wdr.de/2", "https://wdr.de/2"),
                station("4", "WDR 4", "https://wdr.de/4", "https://wdr.de/4"),
                station("2b", "WDR 2 Bergisches Land", "https://wdr.de/2b", "https://wdr.de/2"),
            ),
        )
    }

    @Test fun `quality suffixes are removed from names, nothing else`() {
        val names = mapOf(
            "HardBase.FM - AAC HD 256k - High Definition" to "HardBase.FM",
            "TechnoBase.FM   AAC HD 256k" to "TechnoBase.FM",
            "TechnoBase.FM - AACplus 96k" to "TechnoBase.FM",
            "TranceBase.FM - AAC+ 40k" to "TranceBase.FM",
            "1LIVE DIGGI -- (https)" to "1LIVE DIGGI",
            "SomaFM Groove Salad (128k MP3)" to "SomaFM Groove Salad",
            "Radio Paradise Main Mix (EU) 320k AAC" to "Radio Paradise Main Mix (EU)",
            "Star FM 87.9" to "Star FM 87.9",
            "80s80s" to "80s80s",
            "MP3" to "MP3",
        )
        names.forEach { (name, expected) -> assertEquals(expected, stationBaseName(name)) }
    }
}
