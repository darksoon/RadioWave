// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.model.PlayerError
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.preload.DeviceState
import de.darksoon.radiowave.core.player.preload.NeighborWarmup
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NeighborPreloadSchedulerTest {

    private fun station(id: String) = Station(uuid = id, name = id, streamUrl = "https://stream.example/$id")

    private val favorites = listOf(station("a"), station("b"), station("c"), station("d"))

    private class FakeWarmup : NeighborWarmup {
        val warmed = mutableListOf<List<String>>()
        var clears = 0
        var hang = false
        var cancelledRounds = 0
        override suspend fun warmUp(stations: List<Station>) {
            warmed += stations.map { it.uuid }
            if (hang) {
                try {
                    awaitCancellation()
                } finally {
                    cancelledRounds++
                }
            }
        }
        override fun clear() {
            clears++
        }
    }

    private val wifi = DeviceState(onUnmeteredWifi = true, powerSaveMode = false, deviceThrottling = false)

    private inner class Fixture(scope: TestScope, enabled: Boolean = true) {
        val player = MutableStateFlow(PlayerState())
        val settings = MutableStateFlow(AppSettingsState(preloadNeighbors = enabled))
        val device = MutableStateFlow(wifi)
        var queueFailure: Exception? = null
        val warmup = FakeWarmup()
        val scheduler = NeighborPreloadScheduler(
            scope = scope.backgroundScope,
            playerState = player,
            settings = settings,
            deviceStates = device,
            queueFor = { _ -> queueFailure?.let { throw it }; favorites },
            warmup = warmup,
            settleDelayMs = SETTLE,
            refreshIntervalMs = REFRESH,
        )

        fun play(id: String) {
            player.value = PlayerState(currentStation = station(id), isPlaying = true)
        }
    }

    @Test
    fun `prepares next and previous after the station settled`() = runTest {
        val f = Fixture(this)
        f.scheduler.start()
        f.play("b")
        advanceTimeBy(SETTLE - 1)
        runCurrent()
        assertTrue(f.warmup.warmed.isEmpty())
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf(listOf("c", "a")), f.warmup.warmed)
    }

    @Test
    fun `off by default - nothing is prepared`() = runTest {
        val f = Fixture(this, enabled = false)
        f.scheduler.start()
        f.play("b")
        advanceTimeBy(REFRESH * 3)
        runCurrent()
        assertTrue(f.warmup.warmed.isEmpty())
    }

    @Test
    fun `never on mobile data`() = runTest {
        val f = Fixture(this)
        f.device.value = wifi.copy(onUnmeteredWifi = false)
        f.scheduler.start()
        f.play("b")
        advanceTimeBy(REFRESH * 2)
        runCurrent()
        assertTrue(f.warmup.warmed.isEmpty())
        assertTrue(f.warmup.clears > 0)
    }

    @Test
    fun `not in battery saver, thermal mode or when the device throttles`() = runTest {
        val battery = Fixture(this).apply { device.value = wifi.copy(powerSaveMode = true) }
        val throttled = Fixture(this).apply { device.value = wifi.copy(deviceThrottling = true) }
        val thermal = Fixture(this).apply { settings.value = settings.value.copy(thermalMode = true) }
        listOf(battery, throttled, thermal).forEach { fixture ->
            fixture.scheduler.start()
            fixture.play("b")
        }
        advanceTimeBy(REFRESH * 2)
        runCurrent()
        listOf(battery, throttled, thermal).forEach { assertTrue(it.warmup.warmed.isEmpty()) }
    }

    @Test
    fun `starts once wifi is back while still playing`() = runTest {
        val f = Fixture(this)
        f.device.value = wifi.copy(onUnmeteredWifi = false)
        f.scheduler.start()
        f.play("b")
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        assertTrue(f.warmup.warmed.isEmpty())
        f.device.value = wifi
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        assertEquals(listOf(listOf("c", "a")), f.warmup.warmed)
    }

    @Test
    fun `refreshes while playing`() = runTest {
        val f = Fixture(this)
        f.scheduler.start()
        f.play("b")
        advanceTimeBy(SETTLE + REFRESH + 1)
        runCurrent()
        assertEquals(2, f.warmup.warmed.size)
    }

    @Test
    fun `pause or stop ends it and drops what was prepared`() = runTest {
        val f = Fixture(this)
        f.scheduler.start()
        f.play("b")
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        val clearsBefore = f.warmup.clears
        f.player.value = f.player.value.copy(isPlaying = false)
        runCurrent()
        assertEquals(clearsBefore + 1, f.warmup.clears)
        advanceTimeBy(REFRESH * 3)
        runCurrent()
        assertEquals(1, f.warmup.warmed.size)
    }

    @Test
    fun `an error ends it too`() = runTest {
        val f = Fixture(this)
        f.scheduler.start()
        f.play("b")
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        f.player.value = f.player.value.copy(error = PlayerError.StreamBroken)
        advanceTimeBy(REFRESH * 2)
        runCurrent()
        assertEquals(1, f.warmup.warmed.size)
    }

    @Test
    fun `turning the setting off stops and clears`() = runTest {
        val f = Fixture(this)
        f.scheduler.start()
        f.play("b")
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        f.settings.value = f.settings.value.copy(preloadNeighbors = false)
        runCurrent()
        assertTrue(f.warmup.clears >= 1)
        advanceTimeBy(REFRESH * 2)
        runCurrent()
        assertEquals(1, f.warmup.warmed.size)
    }

    @Test
    fun `quick zapping prepares only the station that stays`() = runTest {
        val f = Fixture(this)
        f.scheduler.start()
        f.play("a")
        advanceTimeBy(1_000)
        f.play("b")
        advanceTimeBy(1_000)
        f.play("c")
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        assertEquals(listOf(listOf("d", "b")), f.warmup.warmed)
    }

    @Test
    fun `a station change keeps what was prepared`() = runTest {
        val f = Fixture(this)
        f.scheduler.start()
        f.play("b")
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        val clearsBefore = f.warmup.clears
        f.play("c") // e.g. "next" — it may be using its prepared redirect right now
        runCurrent()
        assertEquals(clearsBefore, f.warmup.clears)
    }

    @Test
    fun `buffering counts as wanted playback, but preparing waits for real playback`() = runTest {
        val f = Fixture(this)
        f.scheduler.start()
        f.player.value = PlayerState(currentStation = station("b"), isBuffering = true, isLoading = true)
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        assertTrue(f.warmup.warmed.isEmpty())
        f.player.value = f.player.value.copy(isPlaying = true, isBuffering = false, isLoading = false)
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        assertEquals(1, f.warmup.warmed.size)
    }

    @Test
    fun `a failing round doesn't stop the next one`() = runTest {
        val f = Fixture(this)
        f.queueFailure = IllegalStateException("database closed")
        f.scheduler.start()
        f.play("b")
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        assertTrue(f.warmup.warmed.isEmpty())
        f.queueFailure = null
        advanceTimeBy(REFRESH + 1)
        runCurrent()
        assertEquals(1, f.warmup.warmed.size)
    }

    @Test
    fun `leaving wifi cancels a running round at once and drops what was prepared`() = runTest {
        val f = Fixture(this)
        f.warmup.hang = true
        f.scheduler.start()
        f.play("b")
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        assertEquals(1, f.warmup.warmed.size)
        val clearsBefore = f.warmup.clears

        f.device.value = wifi.copy(onUnmeteredWifi = false) // network callback: now mobile data
        runCurrent() // no waiting for the next round

        assertEquals(1, f.warmup.cancelledRounds)
        assertEquals(clearsBefore + 1, f.warmup.clears)
        advanceTimeBy(REFRESH * 2)
        runCurrent()
        assertEquals(1, f.warmup.warmed.size)
    }

    @Test
    fun `battery saver or overheating during playback stops it at once`() = runTest {
        val battery = Fixture(this)
        val thermal = Fixture(this)
        listOf(battery, thermal).forEach { fixture ->
            fixture.warmup.hang = true
            fixture.scheduler.start()
            fixture.play("b")
        }
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        battery.device.value = wifi.copy(powerSaveMode = true)
        thermal.device.value = wifi.copy(deviceThrottling = true)
        runCurrent()
        listOf(battery, thermal).forEach {
            assertEquals(1, it.warmup.cancelledRounds)
            assertTrue(it.warmup.clears >= 1)
        }
    }

    @Test
    fun `device listeners only run while the setting is on`() = runTest {
        val f = Fixture(this, enabled = false)
        f.scheduler.start()
        runCurrent()
        assertEquals(0, f.device.subscriptionCount.value)
        f.settings.value = f.settings.value.copy(preloadNeighbors = true)
        runCurrent()
        assertEquals(1, f.device.subscriptionCount.value)
        f.settings.value = f.settings.value.copy(preloadNeighbors = false)
        runCurrent()
        assertEquals(0, f.device.subscriptionCount.value)
    }

    @Test
    fun `stop cancels and clears`() = runTest {
        val f = Fixture(this)
        f.scheduler.start()
        f.play("b")
        advanceTimeBy(SETTLE + 1)
        runCurrent()
        f.scheduler.stop()
        assertTrue(f.warmup.clears >= 1)
        advanceTimeBy(REFRESH * 3)
        runCurrent()
        assertEquals(1, f.warmup.warmed.size)
    }

    private companion object {
        const val SETTLE = 5_000L
        const val REFRESH = 180_000L
    }
}
