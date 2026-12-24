// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.feature.player

import de.darksoon.radiowave.core.data.repository.CoverArtRepository
import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.model.Country
import de.darksoon.radiowave.core.model.Genre
import de.darksoon.radiowave.core.model.SimilarStation
import de.darksoon.radiowave.core.model.SimilarStationsResult
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SimilarStationsTest {

    private val repository = FakeStationRepository()
    private val source = station("src", "Jazz FM", tags = listOf("jazz", "smooth"), country = "Germany")

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // Ranking, duplicates and the country fallback: SimilarStationRankerTest (core-model) and
    // SimilarStationsLookupTest (core-data).

    @Test
    fun `nothing is looked up before the sheet opens`() {
        val viewModel = PlayerViewModel(NoCoverArt, repository)
        assertEquals(0, repository.calls)
        assertNull(viewModel.similarStations.value.result)
    }

    @Test
    fun `retries without suggestions and keeps a list it has`() {
        val viewModel = PlayerViewModel(NoCoverArt, repository)

        for (nothing in listOf(SimilarStationsResult.NoMatch, SimilarStationsResult.Unavailable)) {
            repository.result = nothing
            viewModel.loadSimilarStations(source)
            assertEquals(nothing, viewModel.similarStations.value.result)
        }
        assertEquals(2, repository.calls)

        val found = SimilarStationsResult.Found(listOf(SimilarStation(station("a", "Smooth Jazz 24"), listOf("jazz"))))
        repository.result = found
        viewModel.loadSimilarStations(source)
        assertEquals(3, repository.calls)
        assertEquals(found, viewModel.similarStations.value.result)

        // Opened again: the list stays while the repository is asked, also if that fails.
        repository.gate = CompletableDeferred()
        repository.result = SimilarStationsResult.Unavailable
        viewModel.loadSimilarStations(source)
        assertEquals(found, viewModel.similarStations.value.result)
        repository.gate?.complete(Unit)
        assertEquals(found, viewModel.similarStations.value.result)

        // Settings changed meanwhile: the new answer counts.
        repository.gate = null
        repository.result = SimilarStationsResult.NoMatch
        viewModel.loadSimilarStations(source)
        assertEquals(SimilarStationsResult.NoMatch, viewModel.similarStations.value.result)

        viewModel.loadSimilarStations(station("other", "Other"))
        assertEquals("other", viewModel.similarStations.value.sourceStationUuid)
    }

    @Test
    fun `a new station replaces a running lookup and hides the old list`() {
        val viewModel = PlayerViewModel(NoCoverArt, repository)
        repository.gate = CompletableDeferred()
        viewModel.loadSimilarStations(source)
        viewModel.loadSimilarStations(source)
        assertEquals(1, repository.calls)
        assertNull(viewModel.similarStations.value.result)

        val slow = repository.gate
        repository.gate = null
        viewModel.loadSimilarStations(station("other", "Other"))
        slow?.complete(Unit)
        assertEquals("other", viewModel.similarStations.value.sourceStationUuid)
        assertEquals(SimilarStationsResult.NoMatch, viewModel.similarStations.value.result)
    }

    private fun station(
        uuid: String,
        name: String,
        tags: List<String> = emptyList(),
        country: String? = null,
        streamUrl: String = "https://example.org/$uuid",
    ) = Station(uuid = uuid, name = name, streamUrl = streamUrl, tags = tags, country = country)

    private object NoCoverArt : CoverArtRepository {
        override suspend fun fetchCoverArt(artist: String?, title: String?): String? = null
        override fun clearCache() = Unit
    }

    private class FakeStationRepository : StationRepository {
        var result: SimilarStationsResult = SimilarStationsResult.NoMatch
        var gate: CompletableDeferred<Unit>? = null
        var calls = 0

        override suspend fun findSimilarStations(station: Station): SimilarStationsResult {
            calls++
            gate?.await()
            return result
        }

        override suspend fun getSimilarStations(station: Station): List<Station> = emptyList()

        override fun searchStations(query: String): Flow<List<Station>> = emptyFlow()
        override fun getTopStations(): Flow<List<Station>> = emptyFlow()
        override fun getStationsByCountry(countryCode: String): Flow<List<Station>> = emptyFlow()
        override fun getStationsByTag(tag: String): Flow<List<Station>> = emptyFlow()
        override suspend fun getStationVariants(station: Station): List<Station> = listOf(station)
        override fun getTags(): Flow<List<Genre>> = emptyFlow()
        override fun getCountries(): Flow<List<Country>> = emptyFlow()
        override suspend fun registerClick(stationUuid: String) = Unit
    }
}
