// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SimilarStationRankerTest {
    private val source = station("src", "Jazz FM", tags = listOf("jazz", "smooth"), country = "DE", language = "german")

    private fun rank(vararg candidates: Station, from: Station = source, top: Set<String> = emptySet(), limit: Int = 20) =
        SimilarStationRanker.rankByTags(from, candidates.toList(), top, limit)

    private fun List<SimilarStation>.uuids() = map { it.station.uuid }

    @Test
    fun `tags without meaning are ignored`() {
        val tags = listOf(
            "radio", "Music", "FM", "live radio", "Internet-Radio", "104.6", "96.3 fm", "128k", "mp3", "", " ",
            "Germany", "german", "radio germany", "Jazz Radio", "synthwave",
        )
        val station = station("x", "X", tags = tags, country = "DE", language = "german").copy(country = "Germany")
        assertEquals(listOf("Jazz Radio", "synthwave"), SimilarStationRanker.meaningfulTags(station))
    }

    @Test
    fun `spellings of a tag are one tag`() {
        assertEquals(
            listOf("Hip-Hop", "80er"),
            SimilarStationRanker.meaningfulTags(station("x", "X", tags = listOf("Hip-Hop", "hiphop", "hip hop", "80er", "80s", "80's"))),
        )
        val from = station("s", "S", tags = listOf("hip-hop"))
        assertEquals(listOf("Hit"), rank(station("Hit", "Beats", tags = listOf("HIPHOP")), from = from).uuids())
    }

    @Test
    fun `tags in other scripts work`() {
        val from = station("s", "S", tags = listOf("джаз"))
        assertEquals(listOf("a"), rank(station("a", "Радио Джаз", tags = listOf("Джаз")), from = from).uuids())
    }

    @Test
    fun `query tags put specific tags before common ones`() {
        val station = station("x", "X", tags = listOf("pop", "news", "radio", "synthwave", "italo disco", "chillout"))
        assertEquals(listOf("synthwave", "italo disco", "chillout"), SimilarStationRanker.queryTags(station))
    }

    @Test
    fun `a station without a shared telling tag is not similar`() {
        val result = rank(
            station("a", "Same place", tags = listOf("radio", "news"), country = "DE", language = "german", clicks = 100_000),
            from = source.copy(tags = listOf("radio", "jazz")),
        )
        assertTrue(result.isEmpty())
    }

    @Test
    fun `one more shared tag outweighs language, country and popularity together`() {
        val from = station("s", "S", tags = listOf("pop", "news"), country = "DE", language = "german")
        val result = rank(
            station("near", "Near", tags = listOf("pop"), country = "DE", language = "german", clicks = 1_000_000),
            station("far", "Far", tags = listOf("pop", "news", "a1", "b1", "c1"), country = "BR", language = "portuguese"),
            from = from,
            top = setOf("near"),
        )
        assertEquals(listOf("far", "near"), result.uuids())
        assertEquals(listOf("pop", "news"), result.first().sharedTags)
    }

    @Test
    fun `a specific tag counts more than a common one`() {
        val from = station("s", "S", tags = listOf("pop", "synthwave"))
        val result = rank(
            station("common", "Common", tags = listOf("pop"), clicks = 1_000_000),
            station("specific", "Specific", tags = listOf("synthwave")),
            from = from,
        )
        assertEquals(listOf("specific", "common"), result.uuids())
    }

    @Test
    fun `a related tag counts, but less than the same tag`() {
        val result = rank(
            station("related", "Related", tags = listOf("smooth jazz")),
            station("same", "Same", tags = listOf("jazz")),
            station("word", "Word part", tags = listOf("jazzy")),
            from = source.copy(tags = listOf("jazz")),
        )
        assertEquals(listOf("same", "related"), result.uuids())
    }

    @Test
    fun `language and country then popularity order equal tags`() {
        val result = rank(
            station("world", "World", tags = listOf("jazz"), clicks = 5_000),
            station("quiet", "Quiet", tags = listOf("jazz"), country = "DE", language = "german"),
            station("language", "Language", tags = listOf("jazz"), country = "AT", language = "German,English"),
            station("popular", "Popular", tags = listOf("jazz"), country = "DE", language = "german", clicks = 5_000),
        )
        assertEquals(listOf("popular", "quiet", "language", "world"), result.uuids())
    }

    @Test
    fun `the known top list stands in for missing click counts`() {
        val result = rank(
            station("a", "A", tags = listOf("jazz")),
            station("b", "B", tags = listOf("jazz")),
            top = setOf("b"),
        )
        assertEquals(listOf("b", "a"), result.uuids())
    }

    @Test
    fun `leaves out the station itself and its other entries`() {
        val result = rank(
            station("src", "Other name", tags = listOf("jazz")),
            station("bitrate", "JAZZ FM 128 kbps", tags = listOf("jazz"), country = "DE"),
            station("codec", "Jazz-FM (AAC+)", tags = listOf("jazz")),
            station("url", "Renamed", tags = listOf("jazz"), streamUrl = "http://www.example.org/src/"),
            station("other", "Jazz Radio", tags = listOf("jazz"), country = "DE"),
        )
        assertEquals(listOf("other"), result.uuids())
    }

    @Test
    fun `the same name in another country is another station`() {
        val result = rank(station("nl", "Jazz FM", tags = listOf("jazz"), country = "NL"))
        assertEquals(listOf("nl"), result.uuids())
    }

    @Test
    fun `numbers keep stations apart`() {
        val from = station("b1", "Bayern 1", tags = listOf("schlager"), country = "DE")
        val result = rank(station("b3", "Bayern 3", tags = listOf("schlager"), country = "DE"), from = from)
        assertEquals(listOf("b3"), result.uuids())
    }

    @Test
    fun `several entries of a suggestion become one with the better stream`() {
        val result = rank(
            station("low", "Swing", tags = listOf("jazz"), clicks = 900, bitrate = 64),
            station("mid", "Blue", tags = listOf("jazz"), clicks = 500),
            station("high", "Swing 320k", tags = listOf("jazz"), clicks = 10, bitrate = 320),
        )
        assertEquals(listOf("high", "mid"), result.uuids())
    }

    @Test
    fun `entries without stream or name are dropped and the limit holds`() {
        val many = (1..30).map { station("m$it", "Station $it", tags = listOf("jazz")) }
        val broken = listOf(
            station("nostream", "No stream", tags = listOf("jazz"), streamUrl = " "),
            station("noname", " ", tags = listOf("jazz")),
        )
        val result = rank(*(broken + many).toTypedArray(), limit = 5)
        assertEquals(5, result.size)
        assertTrue(result.uuids().all { it.startsWith("m") })
    }

    @Test
    fun `without tags there is no tag ranking`() {
        assertTrue(rank(station("a", "A", tags = listOf("jazz")), from = source.copy(tags = emptyList())).isEmpty())
    }

    @Test
    fun `country ranking keeps the country and prefers the language`() {
        val result = SimilarStationRanker.rankByCountry(
            source.copy(tags = emptyList()),
            listOf(
                station("fr", "Paris", country = "FR"),
                station("en", "Berlin English", country = "de", language = "english", clicks = 1_000),
                station("de", "Berlin", country = "DE", language = "german"),
                station("src", "Jazz FM", country = "DE"),
            ),
        )
        assertEquals(listOf("de", "en"), result.uuids())
        assertTrue(result.all { it.sharedTags.isEmpty() })
    }

    private fun station(
        uuid: String,
        name: String,
        tags: List<String> = emptyList(),
        country: String? = null,
        language: String? = null,
        clicks: Int = 0,
        bitrate: Int? = null,
        streamUrl: String = "https://example.org/$uuid",
    ) = Station(
        uuid = uuid,
        name = name,
        streamUrl = streamUrl,
        tags = tags,
        countryCode = country,
        language = language,
        clickCount = clicks,
        bitrate = bitrate,
    )
}
