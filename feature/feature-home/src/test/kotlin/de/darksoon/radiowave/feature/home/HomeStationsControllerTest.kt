// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.RecentRepository
import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class) // android.util.Log
@Config(sdk = [34])
class HomeStationsControllerTest {

    private fun station(id: String) = Station(uuid = id, name = id, streamUrl = "https://example.test/$id")
    private var top: Flow<List<Station>> = flowOf(emptyList())

    private inline fun <reified T : Any> fake(crossinline answer: (String) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ ->
            answer(method.name)
        } as T

    private fun controller() = HomeStationsController(
        recentRepository = fake<RecentRepository> { flowOf(listOf(station("recent"))) },
        favoriteRepository = fake<FavoriteRepository> { flowOf((1..20).map { station("f$it") }) },
        stationRepository = fake<StationRepository> { top },
        scope = TestScope(UnconfinedTestDispatcher()),
    )

    @Test fun `history and favorites do not wait for the directory`() {
        top = flow { awaitCancellation() }
        val state = controller().state.value
        assertTrue(state.isLocalReady)
        assertTrue(state.isLoading)
        assertFalse("only a pull shows the spinner", state.isRefreshing)
        assertEquals(listOf("recent"), state.recentStations.map { it.uuid })
        assertEquals(12, state.favoriteStations.size)
    }

    @Test fun `offline they stay, with a hint that the rest is missing`() {
        top = flow { throw IOException("offline") }
        val controller = controller()
        assertTrue(controller.state.value.hasError)
        assertEquals(listOf("recent"), controller.state.value.recentStations.map { it.uuid })

        top = flowOf(listOf(station("top")))
        controller.refresh()
        assertFalse(controller.state.value.hasError)
        assertFalse(controller.state.value.isRefreshing)
        assertEquals(listOf("top"), controller.state.value.topStations.map { it.uuid })
    }

    @Test fun `a pull shows the spinner until the answer is there`() {
        val controller = controller()
        top = flow { awaitCancellation() }
        controller.refresh()
        assertTrue(controller.state.value.isRefreshing)
    }
}
