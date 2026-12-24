// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import de.darksoon.radiowave.core.data.search.SearchCandidates
import de.darksoon.radiowave.core.data.search.SearchRequest
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchControllerTest {

    private val requests = mutableListOf<SearchRequest>()
    private val refreshes = mutableListOf<Boolean>()
    private val showInsecure = MutableStateFlow(true)
    private val similarLookups = mutableListOf<String>()
    private var similar: suspend (Station) -> List<Station> = { emptyList() }
    private var cached = emptyList<Station>()
    private var directoryDelayMs = 200L
    private var directory = listOf(
        station("hb", "HardBase.FM"),
        station("hr", "Hard Rock Heaven"),
        station("jz", "Jazz Radio"),
    )

    private fun station(uuid: String, name: String, scheme: String = "https") =
        Station(uuid = uuid, name = name, streamUrl = "$scheme://$uuid.example/live")

    private fun TestScope.controller(sort: SortOption = SortOption.POPULARITY) = SearchController(
        scope = backgroundScope,
        worker = StandardTestDispatcher(testScheduler),
        showInsecure = showInsecure,
        rankingContext = { RankingContext() },
        initialSort = sort,
        findSimilar = {
            similarLookups += it.uuid
            similar(it)
        },
        search = { request, forceRefresh ->
            flow {
                requests += request
                refreshes += forceRefresh
                if (cached.isNotEmpty()) emit(SearchCandidates(cached, isFinal = false))
                delay(directoryDelayMs)
                emit(SearchCandidates(cached + directory, isFinal = true))
            }
        },
    ).also { runCurrent() }

    private fun TestScope.type(controller: SearchController, text: String) {
        controller.request(SearchRequest(text), immediate = false)
        runCurrent()
    }

    private fun SearchController.names() = state.value.results?.rows?.map { it.name }

    @Test fun `typing waits for a pause and never searches a single letter`() = runTest {
        val controller = controller()
        for (text in listOf("h", "ha", "har", "hard", "hardb")) {
            type(controller, text)
            advanceTimeBy(100)
        }
        assertEquals(emptyList<SearchRequest>(), requests)
        advanceTimeBy(1_000)
        assertEquals(listOf("hardb"), requests.map { it.query })

        type(controller, "h")
        advanceTimeBy(1_000)
        assertEquals(1, requests.size)
        assertNull(controller.state.value.results)
    }

    @Test fun `old results stay while the next search runs`() = runTest {
        val controller = controller()
        type(controller, "hard")
        advanceTimeBy(1_000)
        assertEquals(listOf("Hard Rock Heaven", "HardBase.FM"), controller.names()?.sorted())
        val generation = controller.state.value.results?.generation

        type(controller, "hardbase")
        advanceTimeBy(SearchController.TYPING_PAUSE_MS + 50)
        assertTrue(controller.state.value.isLoading)
        assertFalse("no pull-to-refresh spinner while typing", controller.state.value.isRefreshing)
        assertEquals(2, controller.names()?.size)

        advanceTimeBy(1_000)
        assertFalse(controller.state.value.isLoading)
        assertEquals(listOf("HardBase.FM"), controller.names())
        assertNotEquals("a new search starts at the top", generation, controller.state.value.results?.generation)
    }

    @Test fun `stations from the device are shown when the directory is slow`() = runTest {
        cached = listOf(station("old", "Hardbase Classic"))
        directoryDelayMs = 5_000
        val controller = controller()
        type(controller, "hardbase")
        advanceTimeBy(SearchController.TYPING_PAUSE_MS + SearchController.DIRECTORY_GRACE_MS + 50)
        assertEquals(listOf("Hardbase Classic"), controller.names())
        assertTrue(controller.state.value.isLoading)
        val generation = controller.state.value.results?.generation

        advanceTimeBy(5_000)
        assertEquals(listOf("HardBase.FM", "Hardbase Classic"), controller.names())
        assertEquals("completing keeps the scroll position", generation, controller.state.value.results?.generation)
    }

    @Test fun `a fast directory builds the list only once`() = runTest {
        cached = listOf(station("old", "Hardbase Classic"))
        val controller = controller()
        type(controller, "hardbase")
        advanceTimeBy(SearchController.TYPING_PAUSE_MS + 150)
        assertNull(controller.state.value.results)
        advanceTimeBy(200)
        assertEquals(2, controller.names()?.size)
    }

    @Test fun `an unsuitable device result does not count as nothing found`() = runTest {
        cached = listOf(station("jz", "Jazz Radio"))
        directoryDelayMs = 5_000
        val controller = controller()
        type(controller, "hardbase")
        advanceTimeBy(2_000)
        assertNull(controller.state.value.results)
        assertTrue(controller.state.value.isLoading)
    }

    @Test fun `filters apply at once, combine with the text and can be removed one by one`() = runTest {
        val controller = controller()
        controller.request(SearchRequest("hard", countryCode = "DE", tag = "rock"), immediate = true)
        runCurrent()
        assertEquals(listOf(SearchRequest("hard", "DE", "rock")), requests)
        controller.request(SearchRequest("hard", countryCode = "DE"), immediate = true)
        runCurrent()
        controller.request(SearchRequest("h", countryCode = "DE"), immediate = false)
        advanceTimeBy(1_000)
        assertEquals(SearchRequest("", "DE"), requests.last())
    }

    @Test fun `sorting and the https setting work on the loaded list without a new search`() = runTest {
        directory = listOf(station("b", "Rock B"), station("a", "Rock"), station("c", "A Rock", scheme = "http"))
        val controller = controller()
        type(controller, "rock")
        advanceTimeBy(1_000)
        assertEquals(listOf("Rock", "Rock B", "A Rock"), controller.names())

        controller.sortBy(SortOption.NAME)
        runCurrent()
        assertEquals(listOf("A Rock", "Rock", "Rock B"), controller.names())

        showInsecure.value = false
        runCurrent()
        assertEquals(listOf("Rock", "Rock B"), controller.names())
        assertEquals(1, controller.state.value.results?.hiddenInsecure)
        assertEquals(1, requests.size)
    }

    @Test fun `similar stations follow below the results once the text rests`() = runTest {
        similar = { listOf(station("hb", "HardBase.FM"), station("tb", "TechnoBase.FM")) }
        val controller = controller()
        type(controller, "hardbase")
        advanceTimeBy(1_400)
        assertFalse(controller.state.value.isLoading)
        assertEquals("not before a second of rest", emptyList<String>(), similarLookups)
        val before = controller.state.value.results!!

        advanceTimeBy(200)
        val after = controller.state.value.results!!
        assertEquals(listOf("hb"), similarLookups)
        assertEquals(listOf("TechnoBase.FM"), after.similar.map { it.name })
        assertEquals("the results themselves do not change", before, after.copy(similar = emptyList()))
    }

    @Test fun `typing on prevents the lookup, returning to the same text allows it`() = runTest {
        val controller = controller()
        type(controller, "hardbase")
        advanceTimeBy(1_400)
        type(controller, "hardbasex")
        advanceTimeBy(150)
        assertEquals(emptyList<String>(), similarLookups)
        // Back within the typing pause: no new search, but the text must rest again.
        type(controller, "hardbase")
        advanceTimeBy(900)
        assertEquals(emptyList<String>(), similarLookups)
        advanceTimeBy(200)
        assertEquals(listOf("hb"), similarLookups)
        assertEquals(1, requests.size)
    }

    @Test fun `a failed or slow similar lookup leaves the results alone`() = runTest {
        similar = { throw IllegalStateException("offline") }
        val controller = controller()
        type(controller, "hardbase")
        advanceTimeBy(3_000)
        assertEquals(1, similarLookups.size)
        assertEquals(listOf("HardBase.FM"), controller.names())
        assertEquals(emptyList<StationRow>(), controller.state.value.results?.similar)

        // The next search still works and cancels a running lookup.
        similar = { delay(60_000); listOf(station("tb", "TechnoBase.FM")) }
        type(controller, "jazz")
        advanceTimeBy(3_000)
        type(controller, "hardbase")
        advanceTimeBy(1_000)
        assertEquals(listOf("HardBase.FM"), controller.names())
        assertEquals(emptyList<StationRow>(), controller.state.value.results?.similar)
    }

    @Test fun `no lookup for a mere typo match or for many results`() = runTest {
        val controller = controller()
        type(controller, "harbase")
        advanceTimeBy(3_000)
        assertEquals(listOf("HardBase.FM"), controller.names())

        directory = (1..5).map { station("r$it", "Rock $it") }
        type(controller, "rock")
        advanceTimeBy(3_000)
        assertEquals(5, controller.names()?.size)
        assertEquals(emptyList<String>(), similarLookups)
    }

    @Test fun `the search key asks again after a failure, otherwise not`() = runTest {
        val controller = controller()
        type(controller, "hard")
        advanceTimeBy(1_000)
        controller.submit(SearchRequest("hard"), retry = false)
        advanceTimeBy(1_000)
        assertEquals(1, requests.size)
        controller.submit(SearchRequest("hard"), retry = true)
        advanceTimeBy(1_000)
        assertEquals(listOf(false, true), refreshes)
    }

    @Test fun `a restored sort order applies to the first search`() = runTest {
        directory = listOf(station("b", "Rock"), station("a", "A Rock"))
        val controller = controller(SortOption.NAME)
        type(controller, "rock")
        advanceTimeBy(1_000)
        assertEquals(listOf("A Rock", "Rock"), controller.names())
    }

    @Test fun `pull to refresh searches again and shows its spinner`() = runTest {
        val controller = controller()
        type(controller, "hard")
        advanceTimeBy(1_000)
        controller.refresh()
        runCurrent()
        assertTrue(controller.state.value.isRefreshing)
        advanceTimeBy(1_000)
        assertFalse(controller.state.value.isRefreshing)
        assertEquals(listOf(false, true), refreshes)
    }
}
