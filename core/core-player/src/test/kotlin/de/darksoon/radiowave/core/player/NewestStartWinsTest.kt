// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.visualizer.AudioVisualizerTap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Two quick taps: the stream choice of the first may take longer than that of the second. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NewestStartWinsTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    private val slow = Station(uuid = "slow", name = "Slow", streamUrl = "https://example.test/slow")
    private val fast = Station(uuid = "fast", name = "Fast", streamUrl = "https://example.test/fast")

    private val settings = PlaybackTestSettings()
    private val stations = object : PlaybackTestStations() {
        override suspend fun getCachedStationVariants(station: Station): List<Station> {
            if (station.uuid == "slow") delay(1_000)
            return listOf(station, station.copy(uuid = station.uuid + "-2"))
        }
    }
    private val started = mutableListOf<String>()
    private val controller = PlayerControllerImpl(
        ApplicationProvider.getApplicationContext<Context>(),
        stations, settings, FakeCoverArtRepository(), AudioVisualizerTap(), PlaybackCoordinator(),
    )
    private val recording = object : PlayerController by controller {
        override suspend fun playStation(station: Station) {
            started += station.uuid
        }

        override fun stop() = Unit
    }
    private val manager = RadioPlayerManager(recording, StreamQualityResolver(stations, settings), PlaybackCoordinator())

    @Test fun `the last tap wins`() = runTest {
        val first = launch { manager.playStation(slow) }
        runCurrent()
        val second = launch { manager.playStation(fast) }
        first.join()
        second.join()
        assertEquals(listOf("fast"), started)
    }

    @Test fun `a stop calls off a start that is still being prepared`() = runTest {
        val start = launch { manager.playStation(slow) }
        runCurrent()
        manager.stop()
        start.join()
        assertEquals(emptyList<String>(), started)
    }

    @Test fun `a stop does not call off the alarm`() = runTest {
        manager.beginAlarm()
        val start = launch { manager.playStation(slow) }
        runCurrent()
        manager.stop()
        start.join()
        assertEquals(listOf("slow"), started)
    }

    @Test fun `one start after the other plays both`() = runTest {
        manager.playStation(slow)
        manager.playStation(fast)
        assertEquals(listOf("slow", "fast"), started)
    }
}
