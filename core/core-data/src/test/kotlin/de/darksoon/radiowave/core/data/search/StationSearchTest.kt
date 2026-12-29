// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.search

import de.darksoon.radiowave.core.data.repository.DirectoryAnswer
import de.darksoon.radiowave.core.data.repository.DirectoryQuery
import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.model.Country
import de.darksoon.radiowave.core.model.Genre
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.search.SearchCategory
import de.darksoon.radiowave.core.model.search.StationSearchRanker
import de.darksoon.radiowave.core.model.search.hasTag
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StationSearchTest {

    private val repository = FakeDirectory(
        station("hb", "HardBase.FM", "DE", "hardstyle"),
        station("tb", "TechnoBase.FM", "DE", "techno", "hardstyle"),
        station("1l", "1LIVE", "DE", "pop"),
        station("w1", "WDR 1 LIVE", "DE"),
        station("mu", "Radio München", "DE"),
        station("oe", "Radio Österreich", "AT"),
        station("kr", "Kronehit", "AT", "pop"),
        station("us", "Hard Rock Radio", "US", "rock"),
    )
    private val search = StationSearch(repository)

    private fun station(uuid: String, name: String, country: String, vararg tags: String) = Station(
        uuid = uuid,
        name = name,
        streamUrl = "https://example.test/$uuid",
        countryCode = country,
        tags = tags.toList(),
    )

    private suspend fun find(query: String = "", country: String? = null, tag: String? = null): List<String> {
        val result = search.search(SearchRequest(query, country, tag)).toList().last()
        assertTrue(result.isFinal)
        return StationSearchRanker.rank(query, result.stations, SearchCategory.of(query)).map { it.station.uuid }
    }

    @Test fun `an exact name needs a single request`() = runTest {
        assertEquals(listOf("hb"), find("hardbase"))
        assertEquals(listOf(DirectoryQuery("hardbase")), repository.requests)
    }

    @Test fun `other spellings are asked for when the typed one finds nothing suitable`() = runTest {
        assertEquals("hb", find("hard base").first())
        assertEquals("hb", find("hardbase fm").first())
        assertEquals("1l", find("eins live").first())
    }

    @Test fun `typos are found through intact parts of the word`() = runTest {
        for (query in listOf("harbase", "hardbsae", "technobsae", "muenchen")) {
            repository.requests.clear()
            val expected = when (query) {
                "technobsae" -> "tb"
                "muenchen" -> "mu"
                else -> "hb"
            }
            assertEquals(query, expected, find(query).firstOrNull())
            assertTrue("$query: ${repository.requests}", repository.requests.size <= 4)
        }
    }

    @Test fun `nothing suitable stays nothing and costs few requests`() = runTest {
        assertEquals(emptyList<String>(), find("xyzxyzxyz"))
        assertTrue(repository.requests.size <= 4)
    }

    @Test fun `genre and country words also search by genre and country`() = runTest {
        assertEquals(setOf("hb", "tb"), find("Hardstyle").toSet())
        assertEquals(listOf("oe", "kr"), find("Österreich"))
    }

    @Test fun `filters combine with the text and with each other`() = runTest {
        assertEquals(listOf("us"), find("hard", country = "US"))
        assertEquals(listOf("hb"), find("hard", tag = "hardstyle"))
        assertEquals(emptyList<String>(), find("hard", country = "AT"))
        assertEquals(listOf("kr"), find(country = "AT", tag = "pop"))
        assertEquals(setOf("oe", "kr"), find(country = "AT").toSet())
        // The word "pop" as text within a country.
        assertEquals(listOf("kr"), find("pop", country = "AT"))
    }

    @Test fun `stations on the device come first and are completed once`() = runTest {
        repository.cached += station("old", "Hardbase Classic", "DE")
        val results = search.search(SearchRequest("hardbase")).toList()
        assertEquals(listOf(false, true), results.map { it.isFinal })
        assertEquals(listOf("old"), results.first().stations.map { it.uuid })
        assertEquals(setOf("old", "hb"), results.last().stations.map { it.uuid }.toSet())
    }

    @Test fun `an unreachable directory is asked only once`() = runTest {
        repository.down = true
        repository.cached += station("old", "HardBase Classic", "DE")
        assertEquals(listOf("old"), find("hard base"))
        assertEquals(1, repository.requests.size)
        assertFalse(search.search(SearchRequest("hard base")).toList().last().limitReached)
    }

    @Test fun `a cut off list from the device is reported`() = runTest {
        repository.down = true
        repository.cachedLimitReached = true
        repository.cached += station("old", "Rock Radio", "DE", "rock")
        assertTrue(search.search(SearchRequest(tag = "rock")).toList().last().limitReached)
    }

    @Test fun `typo parts are the longer intact pieces`() {
        assertEquals(listOf("base", "har"), StationSearch.typoParts("harbase"))
        assertEquals(listOf("antene", "bayern", "ene"), StationSearch.typoParts("Antene Bayern"))
        assertEquals("münchen", StationSearch.typoParts("muenchen").first())
        assertEquals(emptyList<String>(), StationSearch.typoParts("ab"))
    }

    @Test fun `recent terms are unique, newest first and limited`() {
        val terms = (1..9).fold(emptyList<String>()) { list, n -> RecentSearchStore.withTerm(list, "term $n") }
        assertEquals(RecentSearchStore.MAX_TERMS, terms.size)
        assertEquals("term 9", terms.first())
        assertEquals(listOf("Jazz", "rock"), RecentSearchStore.withTerm(listOf("rock", "jazz"), " Jazz "))
        assertEquals(listOf("rock"), RecentSearchStore.withTerm(listOf("rock"), "a"))
    }

    /** Literal, case-insensitive substring search like the real directory. */
    private class FakeDirectory(vararg stations: Station) : StationRepository {
        private val directory = stations.toList()
        val requests = mutableListOf<DirectoryQuery>()
        val cached = mutableListOf<Station>()
        var cachedLimitReached = false
        var down = false

        override suspend fun findCached(query: DirectoryQuery) =
            DirectoryAnswer(cached.toList(), limitReached = cachedLimitReached)

        override suspend fun findInDirectory(query: DirectoryQuery, forceRefresh: Boolean): DirectoryAnswer {
            requests += query
            if (down) return DirectoryAnswer(emptyList(), failed = true)
            return DirectoryAnswer(
                directory.filter { station ->
                    station.name.contains(query.name, ignoreCase = true) &&
                        (query.countryCode == null || station.countryCode == query.countryCode) &&
                        (query.tag?.let(station::hasTag) ?: true)
                },
            )
        }

        override fun searchStations(query: String): Flow<List<Station>> = emptyFlow()
        override fun getTopStations(): Flow<List<Station>> = emptyFlow()
        override fun getStationsByCountry(countryCode: String): Flow<List<Station>> = emptyFlow()
        override fun getStationsByTag(tag: String): Flow<List<Station>> = emptyFlow()
        override suspend fun getStationVariants(station: Station): List<Station> = listOf(station)
        override suspend fun getSimilarStations(station: Station): List<Station> = emptyList()
        override fun getTags(): Flow<List<Genre>> = emptyFlow()
        override fun getCountries(): Flow<List<Country>> = emptyFlow()
        override suspend fun registerClick(stationUuid: String) = Unit
    }
}
