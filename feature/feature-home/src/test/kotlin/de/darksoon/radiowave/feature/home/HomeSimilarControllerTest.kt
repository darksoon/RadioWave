// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.model.Country
import de.darksoon.radiowave.core.model.Genre
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeSimilarControllerTest {
    private val repository = FakeRepository()
    private var now = 0L
    private val controller = HomeSimilarController(repository, TestScope(UnconfinedTestDispatcher())) { now }

    private fun station(uuid: String) = Station(uuid = uuid, name = uuid, streamUrl = "https://example.org/$uuid")

    @Test
    fun `station changes keep the list for half an hour`() {
        repository.result = listOf(station("x"))
        controller.onStation(station("a"))
        repeat(10) { controller.onStation(station("b$it")) }
        assertEquals(listOf("a"), repository.asked)
        assertEquals("a", controller.state.value.source?.uuid)

        now += HomeSimilarController.KEEP_MS
        repository.result = listOf(station("y"))
        controller.onStation(station("c"))
        assertEquals(listOf("a", "c"), repository.asked)
        assertEquals("c", controller.state.value.source?.uuid)
        assertEquals(listOf("y"), controller.state.value.stations.map { it.uuid })
    }

    @Test
    fun `an empty answer is retried, but not at once`() {
        controller.onStation(station("a"))
        controller.onStation(station("b"))
        assertEquals(listOf("a"), repository.asked)
        assertTrue(controller.state.value.stations.isEmpty())

        now += HomeSimilarController.RETRY_MS
        repository.result = listOf(station("x"))
        controller.onStation(station("b"))
        assertEquals(listOf("a", "b"), repository.asked)
        assertEquals("b", controller.state.value.source?.uuid)
    }

    @Test
    fun `a failed refresh keeps the old list`() {
        repository.result = listOf(station("x"))
        controller.onStation(station("a"))
        now += HomeSimilarController.KEEP_MS
        repository.result = emptyList()
        controller.onStation(station("b"))
        assertEquals(2, repository.asked.size)
        assertEquals("a", controller.state.value.source?.uuid)
    }

    @Test
    fun `a running lookup is not doubled`() {
        repository.gate = CompletableDeferred()
        controller.onStation(station("a"))
        now += HomeSimilarController.KEEP_MS
        controller.onStation(station("b"))
        assertEquals(listOf("a"), repository.asked)
    }

    private class FakeRepository : StationRepository {
        val asked = mutableListOf<String>()
        var result: List<Station> = emptyList()
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun getSimilarStations(station: Station): List<Station> {
            asked += station.uuid
            gate?.await()
            return result
        }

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
