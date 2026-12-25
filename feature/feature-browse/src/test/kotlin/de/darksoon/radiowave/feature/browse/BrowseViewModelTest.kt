// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import android.content.Context
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.RecentRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.data.search.RecentSearchStore
import de.darksoon.radiowave.core.data.search.StationSearch
import de.darksoon.radiowave.core.model.AppSettings
import de.darksoon.radiowave.core.model.Country
import de.darksoon.radiowave.core.model.Genre
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.PlayerController
import de.darksoon.radiowave.core.player.RadioPlayerManager
import de.darksoon.radiowave.core.player.StreamHealthStore
import de.darksoon.radiowave.core.player.StreamNetworkInfo
import de.darksoon.radiowave.core.player.StreamQualityResolver
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrowseViewModelTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var played = CompletableDeferred<Station>()

    private val streams = listOf(64, 128, 320).map { kbps ->
        Station(
            uuid = "x$kbps",
            name = "Sender X",
            streamUrl = "https://sender-x.example/$kbps",
            homepageUrl = "https://sender-x.example",
            countryCode = "DE",
            bitrate = kbps,
        )
    }

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(): BrowseViewModel {
        val stations = Stations()
        val settings = Settings(context)
        val controller = fake<PlayerController> { name, args ->
            when (name) {
                "getPlayerState" -> MutableStateFlow(PlayerState())
                "playStation" -> played.complete(args[0] as Station).let { }
                else -> error("Unexpected call: $name")
            }
        }
        val resolver = StreamQualityResolver(stations, settings, StreamNetworkInfo(context), StreamHealthStore(context))
        return BrowseViewModel(
            savedState = SavedStateHandle(),
            stationRepository = stations,
            favoriteRepository = fake<FavoriteRepository> { _, _ -> flowOf(emptyList<Station>()) },
            recentRepository = Recents(),
            playerManager = RadioPlayerManager(controller, resolver, PlaybackCoordinator()),
            settingsRepository = settings,
            recentSearchStore = RecentSearchStore(context),
            stationSearch = StationSearch(stations),
        )
    }

    private inline fun <reified T : Any> fake(crossinline answer: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            answer(method.name, args ?: emptyArray())
        } as T

    private suspend fun BrowseViewModel.playing(start: BrowseViewModel.() -> Unit): Int? {
        played = CompletableDeferred()
        start()
        return played.await().bitrate
    }

    @Test fun `a picked quality plays exactly, the line itself follows the settings`() = runTest {
        val viewModel = viewModel()
        val row = StationRow(key = "x", station = streams[2], name = "Sender X", variants = streams)
        assertEquals(128, viewModel.playing { playStation(row.station) })
        assertEquals(320, viewModel.playing { playStream(row, streams[2]) })
        assertEquals("same station again", 320, viewModel.playing { playStation(streams[1]) })
        assertEquals(64, viewModel.playing { playStream(row, streams[0]) })
    }

    @Test fun `a genre from the home screen starts a new search, a genre chip narrows the current one`() {
        val viewModel = viewModel()
        viewModel.onSearchTextChange(TextFieldValue("hardbase"))
        viewModel.selectCountry("DE")
        viewModel.selectGenre("rock")
        assertEquals("hardbase", viewModel.searchText.text)
        assertEquals("DE", viewModel.selectedCountry.value)

        viewModel.openGenre("Jazz")
        assertEquals("", viewModel.searchText.text)
        assertNull(viewModel.selectedCountry.value)
        assertEquals("jazz", viewModel.selectedGenre.value)
    }

    private class Settings(context: Context) : SettingsRepository(context) {
        // A getter: the base class already reads it in its constructor.
        override val data: Flow<AppSettingsState>
            get() = flowOf(AppSettingsState(defaultAudioQuality = AppSettings.QUALITY_MEDIUM))
    }

    private class Recents : RecentRepository {
        override fun getRecentStations(limit: Int): Flow<List<Station>> = flowOf(emptyList())
        override fun getFrequentStations(sinceMs: Long, limit: Int): Flow<List<Station>> = flowOf(emptyList())
        override suspend fun addRecentStation(station: Station) = Unit
        override suspend fun clearHistory() = Unit
    }

    private inner class Stations : StationRepository {
        override suspend fun getCachedStationVariants(station: Station): List<Station> = streams
        override fun searchStations(query: String): Flow<List<Station>> = emptyFlow()
        override fun getTopStations(): Flow<List<Station>> = emptyFlow()
        override fun getStationsByCountry(countryCode: String): Flow<List<Station>> = emptyFlow()
        override fun getStationsByTag(tag: String): Flow<List<Station>> = emptyFlow()
        override suspend fun getStationVariants(station: Station): List<Station> = streams
        override suspend fun getSimilarStations(station: Station): List<Station> = emptyList()
        override fun getTags(): Flow<List<Genre>> = emptyFlow()
        override fun getCountries(): Flow<List<Country>> = emptyFlow()
        override suspend fun registerClick(stationUuid: String) = Unit
    }
}
