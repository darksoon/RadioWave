// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import de.darksoon.radiowave.core.data.search.SearchCandidates
import de.darksoon.radiowave.core.data.search.SearchRequest
import de.darksoon.radiowave.core.model.Station
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchResultsBuilderTest {

    private fun station(uuid: String, name: String, clicks: Int = 0, secure: Boolean = true, country: String = "Germany") =
        Station(
            uuid = uuid,
            name = name,
            streamUrl = (if (secure) "https" else "http") + "://station.example/$uuid",
            homepageUrl = "https://station.example/",
            country = country,
            countryCode = "DE",
            clickCount = clicks,
        )

    private fun build(
        query: String,
        stations: List<Station>,
        sort: SortOption = SortOption.POPULARITY,
        showInsecure: Boolean = true,
        previous: SearchResults? = null,
    ) = buildSearchResults(
        request = SearchRequest(query),
        candidates = SearchCandidates(stations, isFinal = true),
        sortOption = sort,
        showInsecure = showInsecure,
        context = RankingContext(),
        generation = 1,
        previous = previous,
    )

    private fun SearchResults.names() = rows.map { it.name }

    @Test fun `late results do not reorder visible lines, better ones are inserted`() {
        val first = build("rock", listOf(station("a", "Rock A"), station("b", "Rock B")))
        assertEquals(listOf("Rock A", "Rock B"), first.names())

        // The directory now knows how popular B is, and has two more stations.
        val completed = build(
            "rock",
            listOf(
                station("a", "Rock A", clicks = 1),
                station("b", "Rock B", clicks = 9_000),
                station("x", "Rock"),
                station("z", "Hardrock"),
            ),
            previous = first,
        )
        assertEquals(listOf("Rock", "Rock A", "Rock B", "Hardrock"), completed.names())
    }

    @Test fun `a line keeps its key when a better quality is added`() {
        val first = build("bob", listOf(station("low", "Radio Bob", secure = false)))
        val completed = build("bob", listOf(station("low", "Radio Bob", secure = false), station("high", "Radio Bob")), previous = first)
        assertEquals(first.rows.single().key, completed.rows.single().key)
        assertEquals("high", completed.rows.single().station.uuid)
        assertEquals(2, completed.rows.single().variants.size)
    }

    @Test fun `stations without https are counted when hidden, not their single streams`() {
        val stations = listOf(
            station("both1", "Rock One"),
            station("both2", "Rock One", secure = false),
            station("only1", "Rock Two", secure = false),
            station("only2", "Rock Two", secure = false),
        )
        val hidden = build("rock", stations, showInsecure = false)
        assertEquals(listOf("Rock One"), hidden.names())
        assertEquals(listOf("both1"), hidden.rows.single().variants.map { it.uuid })
        assertEquals(1, hidden.hiddenInsecure)

        val shown = build("rock", stations)
        assertEquals(2, shown.rows.size)
        assertEquals(0, shown.hiddenInsecure)
    }

    @Test fun `an explicit sort order wins over the ranking`() {
        val stations = listOf(
            station("1", "Rock", country = "Norway"),
            station("2", "Classic Rock", country = "Austria"),
            station("3", "Bay Rock", country = " "),
        )
        assertEquals(listOf("Rock", "Bay Rock", "Classic Rock"), build("rock", stations).names())
        assertEquals(listOf("Bay Rock", "Classic Rock", "Rock"), build("rock", stations, SortOption.NAME).names())
        assertEquals(listOf("Classic Rock", "Rock", "Bay Rock"), build("rock", stations, SortOption.COUNTRY).names())
    }
}
