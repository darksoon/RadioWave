// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import de.darksoon.radiowave.core.data.search.SearchCandidates
import de.darksoon.radiowave.core.data.search.SearchRequest
import de.darksoon.radiowave.core.model.Station
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class SearchResultsBuilderTest {

    private fun station(uuid: String, name: String, clicks: Int = 0, secure: Boolean = true, code: String? = "DE") =
        Station(
            uuid = uuid,
            name = name,
            streamUrl = (if (secure) "https" else "http") + "://station.example/$uuid",
            homepageUrl = "https://station.example/",
            country = "Directory name",
            countryCode = code,
            clickCount = clicks,
        )

    private fun build(
        query: String,
        stations: List<Station>,
        sort: SortOption = SortOption.POPULARITY,
        showInsecure: Boolean = true,
        previous: SearchResults? = null,
        similar: List<Station> = emptyList(),
        limitReached: Boolean = false,
        country: String? = null,
        locale: Locale = Locale.ENGLISH,
    ) = buildSearchResults(
        request = SearchRequest(query, country),
        candidates = SearchCandidates(stations, isFinal = true, limitReached = limitReached),
        sortOption = sort,
        showInsecure = showInsecure,
        context = RankingContext(locale = locale),
        generation = 1,
        previous = previous,
        similar = similar,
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

    @Test fun `a line that falls apart loses nothing`() {
        fun entry(uuid: String, home: String) = Station(uuid = uuid, name = "Radio Star", streamUrl = "https://$uuid.example/live", homepageUrl = home, countryCode = "DE")
        val first = build("star", listOf(entry("a", "https://one.example"), entry("b", "https://one.example")))
        assertEquals(1, first.rows.size)
        for (order in listOf(listOf("a", "b"), listOf("b", "a"))) {
            val split = build("star", order.map { entry(it, "https://$it-own.example") }, previous = first)
            assertEquals(setOf("a", "b"), split.rows.map { it.station.uuid }.toSet())
            assertEquals(2, split.rows.map { it.key }.toSet().size)
        }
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

    @Test fun `similar stations leave out what was found and streams the user hides`() {
        val found = listOf(station("a", "Rock One"))
        val similar = listOf(
            station("a", "Rock One"),
            station("a2", "Rock One - MP3 128k"),
            station("http", "Metal Two", secure = false),
        ) + (1..12).map { station("s$it", "Similar Nr $it x") }
        val results = build("rock one", found, showInsecure = false, similar = similar)
        assertEquals(listOf("Rock One"), results.names())
        assertEquals((1..8).map { "s$it" }, results.similar.map { it.station.uuid })
        assertEquals(0, results.hiddenInsecure)

        assertEquals(8, build("rock one", found, similar = similar, country = "de").similar.size)
        assertEquals(0, build("rock one", found, similar = similar, country = "AT").similar.size)
    }

    @Test fun `the heart finds other streams of the station but no namesakes`() {
        fun kiss(uuid: String, state: String, stream: String) = Station(
            uuid = uuid,
            name = "96.1 KISS FM",
            streamUrl = "https://stream.revma.ihrhls.com/$stream",
            homepageUrl = "https://$state.iheart.com/",
            countryCode = "US",
        )
        val row = build("kiss", listOf(kiss("pa", "961kiss", "zc2021"))).rows.single()
        val namesake = kiss("ne", "961kissonline", "zc1333")
        val sameStation = kiss("pa-old", "961kiss", "zc2021-aac")
        fun matching(vararg favorites: Station) = FavoriteIndex(favorites.toList()).matching(row).map { it.uuid }
        assertEquals(emptyList<String>(), matching(namesake))
        assertEquals(listOf("pa-old"), matching(namesake, sameStation))
        assertEquals(setOf("pa", "pa-old"), matching(sameStation, namesake, row.station).toSet())
        assertEquals(emptyList<String>(), matching())
    }

    @Test fun `only a short list led by a name match gets similar stations`() {
        val other = listOf(station("x", "Metal Two"))
        val four = (1..4).map { station("r$it", "Rock Nr $it x") }
        assertEquals(1, build("rock", four, similar = other).similar.size)
        val five = four + station("r5", "Rock Nr 5 x")
        assertEquals(null, build("rock", five, similar = other).similarTo)
        assertEquals(0, build("rock", five, similar = other).similar.size)
        // Typo match and no query at all.
        assertEquals(null, build("hardbse", listOf(station("h", "Hardbase"))).similarTo)
        assertEquals(null, build("", listOf(station("h", "Hardbase"))).similarTo)
        assertEquals(null, build("hardbase", emptyList()).similarTo)
        // The best match counts, not the first line of another sort order.
        val sorted = build("rock", listOf(station("1", "Rock"), station("2", "A Rock")), SortOption.NAME)
        assertEquals(listOf("A Rock", "Rock"), sorted.names())
        assertEquals("1", sorted.similarTo?.uuid)
    }

    @Test fun `a cut off list says a round number that is not too high`() {
        fun moreThan(count: Int, cut: Boolean = true) =
            build("rock", (1..count).map { station("r$it", "Rock Nr $it x") }, limitReached = cut).moreThan
        assertEquals(150, moreThan(151))
        assertEquals(100, moreThan(150))
        assertEquals(90, moreThan(100))
        assertEquals(30, moreThan(37))
        assertEquals(null, moreThan(9))
        assertEquals(null, moreThan(151, cut = false))
    }

    @Test fun `an explicit sort order wins over the ranking`() {
        val stations = listOf(
            station("1", "Rock", code = "DE"),
            station("2", "Classic Rock", code = "AT"),
            station("3", "Bay Rock", code = "US"),
        )
        assertEquals(listOf("Rock", "Bay Rock", "Classic Rock"), build("rock", stations).names())
        assertEquals(listOf("Bay Rock", "Classic Rock", "Rock"), build("rock", stations, SortOption.NAME).names())
        // Deutschland, Österreich, Vereinigte Staaten – and Austria, Germany, United States.
        assertEquals(
            listOf("Rock", "Classic Rock", "Bay Rock"),
            build("rock", stations, SortOption.COUNTRY, locale = Locale.GERMAN).names(),
        )
        assertEquals(
            listOf("Classic Rock", "Rock", "Bay Rock"),
            build("rock", stations, SortOption.COUNTRY, locale = Locale.ENGLISH).names(),
        )
    }
}
