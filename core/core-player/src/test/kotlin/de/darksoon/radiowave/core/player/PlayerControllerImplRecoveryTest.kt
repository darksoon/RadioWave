// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.os.Looper
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.visualizer.AudioVisualizerTap
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.model.Country
import de.darksoon.radiowave.core.model.Genre
import de.darksoon.radiowave.core.model.PlayerError
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerControllerImplRecoveryTest {
    private val controllers = mutableListOf<PlayerControllerImpl>()

    @org.junit.After fun releaseControllers() = controllers.forEach { it.release() }

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `scheduleReconnect updates state and increments attempts`() = runTest {
        val controller = createController()
        val station = station(uuid = "s1")

        controller.testScheduleReconnect(
            station = station,
            delayOverrideMs = 50L,
            countAttempt = true,
        )
        runCurrent()

        assertEquals(1, controller.testReconnectAttempts())
        assertTrue(controller.playerState.value.isLoading)
        assertTrue(controller.playerState.value.isBuffering)
    }

    // Found on the emulator: without network the player showed "Paused" between two tries.
    @Test
    fun `the wait between two tries does not look like a pause`() = runTest {
        val controller = createController()
        controller.testSetPlaybackWanted()
        controller.testScheduleReconnect(station = station(uuid = "s1"), delayOverrideMs = 5_000L, countAttempt = true)
        runCurrent()
        // ExoPlayer reports the state after the error itself.
        controller.testPublishBuffering(Player.STATE_IDLE)
        assertTrue(controller.playerState.value.isLoading)
        assertTrue(controller.playerState.value.isBuffering)

        controller.testPublishBuffering(Player.STATE_READY)
        assertEquals(false, controller.playerState.value.isLoading)
    }

    @Test
    fun `an idle player without a pending try is not loading`() = runTest {
        val controller = createController()
        controller.testPublishBuffering(Player.STATE_IDLE)
        assertEquals(false, controller.playerState.value.isLoading)
        assertEquals(false, controller.playerState.value.isBuffering)
    }

    @Test
    fun `triggerPlaybackLostRecovery sets network error when max attempts reached`() = runTest {
        val controller = createController()
        val station = station(uuid = "s2")
        controller.testSetPlaybackLostRecoveryAttempts(4)
        controller.testTriggerPlaybackLostRecovery(station = station, reason = "test")

        assertEquals(PlayerError.NetworkError, controller.playerState.value.error)
        assertEquals(false, controller.playerState.value.isLoading)
        assertEquals(false, controller.playerState.value.isBuffering)
    }

    // FIX 2026-11-01 (Review P1-1)
    @Test
    fun `triggerPlaybackLostRecovery is skipped while a stream failover runs`() = runTest {
        val controller = createController()
        val station = station(uuid = "s4")
        controller.testStartFakeStreamFailover()
        controller.testTriggerPlaybackLostRecovery(station = station, reason = "state-idle")

        assertEquals(0, controller.testPlaybackLostRecoveryAttempts())
    }

    @Test
    fun `triggerPlaybackLostRecovery schedules recovery and marks loading`() = runTest {
        val controller = createController()
        val station = station(uuid = "s3")
        controller.testSetPlayerState(PlayerState(currentStation = station))
        controller.testTriggerPlaybackLostRecovery(station = station, reason = "manual-trigger")
        runCurrent()

        assertEquals(1, controller.testPlaybackLostRecoveryAttempts())
        assertTrue(controller.playerState.value.isLoading)
        assertTrue(controller.playerState.value.isBuffering)
    }

    @Test
    fun `startBufferingWatchdog triggers lost playback recovery after threshold`() = runTest {
        setTimeshiftGuardEnabled(false)
        // initialSnapshotBlocking() picks up timeshiftGuard=false synchronously now,
        // so no extra runCurrent() is needed before arming the watchdog.
        val controller = createController()
        val station = station(uuid = "s4")
        controller.testSetPlayerState(PlayerState(currentStation = station))
        val player = createBufferingPlayerProxy()

        controller.testStartBufferingWatchdog(player)
        runCurrent()
        assertEquals(0, controller.testPlaybackLostRecoveryAttempts())

        advanceTimeBy(STARTUP_STALL_GRACE_MS)
        runCurrent()

        assertEquals(1, controller.testPlaybackLostRecoveryAttempts())
        assertTrue(controller.playerState.value.isLoading)
        assertTrue(controller.playerState.value.isBuffering)
    }

    // FIX 2026-12-14 (Funkloch) ------------------------------------------------------------

    @Test
    fun `fresh connection gets the startup grace before the watchdog fires`() = runTest {
        setTimeshiftGuardEnabled(false)
        val controller = createController()
        val station = station(uuid = "fresh")
        controller.testSetPlayerState(PlayerState(currentStation = station))
        val player = createBufferingPlayerProxy(bufferedPosition = { 0L })

        controller.testStartBufferingWatchdog(player)
        runCurrent()
        advanceTimeBy(STARTUP_STALL_GRACE_MS - 1_000L)
        runCurrent()
        assertEquals(0, controller.testPlaybackLostRecoveryAttempts())

        advanceTimeBy(1_001L)
        runCurrent()
        assertEquals(1, controller.testPlaybackLostRecoveryAttempts())

        // Stop the controller's loops (watchdog / slow retry) before runTest drains the
        // scheduler — otherwise an endless virtual-time loop keeps the test from ending.
        controller.release()
    }

    @Test
    fun `first attempt after the network returned is given up sooner, the next gets the full time`() = runTest {
        setTimeshiftGuardEnabled(false)
        val controller = createController()
        controller.playStation(station(uuid = "returned"))
        runCurrent()
        controller.testHandleDefaultNetworkValidated(false)
        controller.testHandleDefaultNetworkValidated(true)
        advanceTimeBy(1_000L)
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        val player = createBufferingPlayerProxy(bufferedPosition = { 0L })

        controller.testStartBufferingWatchdog(player)
        runCurrent()
        advanceTimeBy(RETURN_STALL_GRACE_MS - 1_000L)
        runCurrent()
        assertEquals(0, controller.testPlaybackLostRecoveryAttempts())
        advanceTimeBy(1_001L)
        runCurrent()
        assertEquals(1, controller.testPlaybackLostRecoveryAttempts())

        advanceTimeBy(1_000L)
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        controller.testStartBufferingWatchdog(player)
        runCurrent()
        advanceTimeBy(STARTUP_STALL_GRACE_MS - 1_000L)
        runCurrent()
        assertEquals(1, controller.testPlaybackLostRecoveryAttempts())
        advanceTimeBy(1_001L)
        runCurrent()
        assertEquals(2, controller.testPlaybackLostRecoveryAttempts())
        controller.release()
    }

    @Test
    fun `rebuffer mid-stream without new data fires after 12 seconds`() = runTest {
        setTimeshiftGuardEnabled(false)
        val controller = createController()
        val station = station(uuid = "rebuffer")
        controller.testSetPlayerState(PlayerState(currentStation = station))
        val player = createBufferingPlayerProxy(bufferedPosition = { 30_000L })

        controller.testStartBufferingWatchdog(player)
        runCurrent()
        advanceTimeBy(11_000L)
        runCurrent()
        assertEquals(0, controller.testPlaybackLostRecoveryAttempts())

        advanceTimeBy(1_001L)
        runCurrent()
        assertEquals(1, controller.testPlaybackLostRecoveryAttempts())

        // Stop the controller's loops (watchdog / slow retry) before runTest drains the
        // scheduler — otherwise an endless virtual-time loop keeps the test from ending.
        controller.release()
    }

    @Test
    fun `watchdog fires once data stops after a period of progress`() = runTest {
        setTimeshiftGuardEnabled(false)
        val controller = createController()
        val station = station(uuid = "then-stall")
        controller.testSetPlayerState(PlayerState(currentStation = station))
        // Data arrives for the first 24 s (buffer follows the clock), then stops at 25 s.
        val player = createBufferingPlayerProxy(bufferedPosition = {
            val now = testScheduler.currentTime
            if (now < 24_000L) now + 1_000L else 25_000L
        })

        controller.testStartBufferingWatchdog(player)
        runCurrent()
        // Progress at 12 s and 24 s, none at 36 s.
        advanceTimeBy(12_000L * 2)
        runCurrent()
        assertEquals(0, controller.testPlaybackLostRecoveryAttempts())

        advanceTimeBy(12_001L)
        runCurrent()
        assertEquals(1, controller.testPlaybackLostRecoveryAttempts())

        // Stop the controller's loops (watchdog / slow retry) before runTest drains the
        // scheduler — otherwise an endless virtual-time loop keeps the test from ending.
        controller.release()
    }

    @Test
    fun `watchdog leaves a slow but working connection alone`() = runTest {
        setTimeshiftGuardEnabled(false)
        val controller = createController()
        val station = station(uuid = "slow")
        controller.testSetPlayerState(PlayerState(currentStation = station))
        var buffered = 0L
        val player = createBufferingPlayerProxy(bufferedPosition = { buffered += 5_000L; buffered })

        controller.testStartBufferingWatchdog(player)
        runCurrent()
        advanceTimeBy(40_000L)
        runCurrent()

        assertEquals(0, controller.testPlaybackLostRecoveryAttempts())

        // Stop the controller's loops (watchdog / slow retry) before runTest drains the
        // scheduler — otherwise an endless virtual-time loop keeps the test from ending.
        controller.release()
    }

    @Test
    fun `losing validation of the default network counts as a network loss`() = runTest {
        val controller = createController()

        controller.testHandleDefaultNetworkValidated(false)

        assertTrue(controller.testNetworkLossObserved())

        // Stop the controller's loops (watchdog / slow retry) before runTest drains the
        // scheduler — otherwise an endless virtual-time loop keeps the test from ending.
        controller.release()
    }

    @Test
    fun `exhausted recovery keeps retrying slowly instead of giving up`() = runTest {
        val controller = createController()
        val station = station(uuid = "dead-spot")
        controller.testSetPlayerState(PlayerState(currentStation = station))
        controller.testSetPlaybackLostRecoveryAttempts(4)

        controller.testTriggerPlaybackLostRecovery(station = station, reason = "test")

        assertEquals(PlayerError.NetworkError, controller.playerState.value.error)
        assertTrue(controller.testIsNetworkRetryActive())

        // Stop the controller's loops (watchdog / slow retry) before runTest drains the
        // scheduler — otherwise an endless virtual-time loop keeps the test from ending.
        controller.release()
    }

    @Test
    fun `slow retry restarts the station after its interval`() = runTest {
        val controller = createController()
        controller.ensureSessionPlayer()
        val station = station(uuid = "retry")
        controller.testSetPlayerState(PlayerState(currentStation = station))
        controller.testSetPlaybackWanted()
        controller.testSetPlaybackLostRecoveryAttempts(4)
        controller.testTriggerPlaybackLostRecovery(station = station, reason = "test")

        assertEquals(0, controller.testNetworkRetryRounds())

        advanceTimeBy(15_001L)
        runCurrent()

        assertEquals(null, controller.playerState.value.error)
        assertEquals(0, controller.testPlaybackLostRecoveryAttempts())
        val player = controller.sessionPlayer()!!
        assertTrue(player.playWhenReady)
        assertTrue(player.playbackState != Player.STATE_IDLE)
        // The automatic restart is no user resume: the round counter (10-minute window)
        // is not reset by it.
        assertEquals(1, controller.testNetworkRetryRounds())

        // Stop the controller's loops (watchdog / slow retry) before runTest drains the
        // scheduler — otherwise an endless virtual-time loop keeps the test from ending.
        controller.release()
    }

    @Test
    fun `slow retry waits while another recovery is still pending`() = runTest {
        val controller = createController()
        controller.ensureSessionPlayer()
        val station = station(uuid = "busy")
        controller.testSetPlayerState(PlayerState(currentStation = station))
        controller.testSetPlaybackWanted()
        controller.testSetPlaybackLostRecoveryAttempts(4)
        controller.testTriggerPlaybackLostRecovery(station = station, reason = "test")
        controller.testScheduleReconnect(station, delayOverrideMs = 60_000L, countAttempt = false)

        advanceTimeBy(15_001L)
        runCurrent()

        assertTrue(controller.testIsNetworkRetryActive())
        assertTrue(controller.testIsReconnectPending())

        // Stop the controller's loops (watchdog / slow retry) before runTest drains the
        // scheduler — otherwise an endless virtual-time loop keeps the test from ending.
        controller.release()
    }

    @Test
    fun `first onAvailable after registering does not restart a fresh connection`() = runTest {
        val controller = createController()
        controller.ensureSessionPlayer()
        val station = station(uuid = "cold-start")
        controller.testSetPlayerState(
            PlayerState(currentStation = station, isLoading = true, isBuffering = true),
        )
        controller.testSetPlaybackWanted()

        controller.testHandleDefaultNetworkAvailable(ShadowNetwork.newInstance(1))
        runCurrent()
        assertFalse(controller.testIsReconnectPending())

        controller.testHandleDefaultNetworkAvailable(ShadowNetwork.newInstance(2))
        runCurrent()
        assertTrue(controller.testIsReconnectPending())

        // Stop the controller's loops (watchdog / slow retry) before runTest drains the
        // scheduler — otherwise an endless virtual-time loop keeps the test from ending.
        controller.release()
    }

    @Test
    fun `stop ends the slow retry`() = runTest {
        val controller = createController()
        val station = station(uuid = "stop")
        controller.testSetPlayerState(PlayerState(currentStation = station))
        controller.testSetPlaybackLostRecoveryAttempts(4)
        controller.testTriggerPlaybackLostRecovery(station = station, reason = "test")
        assertTrue(controller.testIsNetworkRetryActive())

        controller.stop()

        assertFalse(controller.testIsNetworkRetryActive())

        // Stop the controller's loops (watchdog / slow retry) before runTest drains the
        // scheduler — otherwise an endless virtual-time loop keeps the test from ending.
        controller.release()
    }

    @Test
    fun `returning network restarts at once without waiting for the slow retry`() = runTest {
        val controller = createController()
        controller.ensureSessionPlayer()
        val station = station(uuid = "back")
        controller.testSetPlayerState(PlayerState(currentStation = station))
        controller.testSetPlaybackWanted()
        controller.testSetPlaybackLostRecoveryAttempts(4)
        controller.testTriggerPlaybackLostRecovery(station = station, reason = "test")
        assertTrue(controller.testIsNetworkRetryActive())

        controller.testHandleDefaultNetworkValidated(false)
        controller.testHandleDefaultNetworkValidated(true)
        runCurrent()
        assertFalse(controller.testIsNetworkRetryActive())
        assertFalse(controller.testNetworkLossObserved())

        advanceTimeBy(251L)
        runCurrent()

        assertEquals(null, controller.playerState.value.error)
        assertTrue(controller.sessionPlayer()!!.playWhenReady)

        // Stop the controller's loops (watchdog / slow retry) before runTest drains the
        // scheduler — otherwise an endless virtual-time loop keeps the test from ending.
        controller.release()
    }

    @Test
    fun `a returning network does not restart a session paused from outside the app`() = runTest {
        val controller = createController()
        controller.ensureSessionPlayer()
        val station = station(uuid = "paused-in-car")
        controller.testSetPlayerState(
            PlayerState(currentStation = station, error = PlayerError.NetworkError),
        )
        // Pause from the steering wheel / notification: ExoPlayer only, playWhenReady false.
        controller.testSetPlaybackWanted(false)

        controller.testAttemptRecoveryAfterNetworkReturn(force = true)
        advanceTimeBy(251L)
        runCurrent()

        assertFalse(controller.testIsReconnectPending())
        assertFalse(controller.sessionPlayer()!!.playWhenReady)
        controller.release()
    }

    @Test
    fun `a new default network triggers recovery even without onLost`() = runTest {
        val controller = createController()
        controller.ensureSessionPlayer()
        val station = station(uuid = "new-net")
        controller.testSetPlayerState(
            PlayerState(currentStation = station, error = PlayerError.NetworkError),
        )
        controller.testSetPlaybackWanted()

        controller.testAttemptRecoveryAfterNetworkReturn(force = true)
        advanceTimeBy(251L)
        runCurrent()

        assertEquals(null, controller.playerState.value.error)
        assertTrue(controller.sessionPlayer()!!.playWhenReady)

        // Stop the controller's loops (watchdog / slow retry) before runTest drains the
        // scheduler — otherwise an endless virtual-time loop keeps the test from ending.
        controller.release()
    }

    @Test
    fun `network return does nothing without a preceding loss unless forced`() = runTest {
        val controller = createController()
        controller.ensureSessionPlayer()
        val station = station(uuid = "idle")
        controller.testSetPlayerState(
            PlayerState(currentStation = station, error = PlayerError.NetworkError),
        )

        controller.testAttemptRecoveryAfterNetworkReturn(force = false)
        runCurrent()

        assertEquals(PlayerError.NetworkError, controller.playerState.value.error)

        // Stop the controller's loops (watchdog / slow retry) before runTest drains the
        // scheduler — otherwise an endless virtual-time loop keeps the test from ending.
        controller.release()
    }

    // The test now drives the timeshift-guard flag via the shared mutable fake settings
    // repository (instead of writing into the legacy SharedPreferences file).
    private val fakeSettingsRepository = FakeSettingsRepository()

    private fun setTimeshiftGuardEnabled(enabled: Boolean) {
        fakeSettingsRepository.update { it.copy(timeshiftGuard = enabled) }
    }

    private fun createController(): PlayerControllerImpl {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        return PlayerControllerImpl(context, FakeStationRepository(), fakeSettingsRepository, FakeCoverArtRepository(), AudioVisualizerTap(), PlaybackCoordinator()).also(controllers::add)
    }

    private fun createBufferingPlayerProxy(bufferedPosition: () -> Long = { 0L }): ExoPlayer {
        return Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getPlayWhenReady" -> true
                "getPlaybackState" -> Player.STATE_BUFFERING
                "isPlaying" -> false
                "getBufferedPosition" -> bufferedPosition()
                "toString" -> "ExoPlayerBufferingProxy"
                "hashCode" -> 0
                "equals" -> false
                else -> defaultReturnValue(method.returnType)
            }
        } as ExoPlayer
    }

    private fun defaultReturnValue(type: Class<*>): Any? {
        return when {
            !type.isPrimitive -> null
            type == Boolean::class.javaPrimitiveType -> false
            type == Int::class.javaPrimitiveType -> 0
            type == Long::class.javaPrimitiveType -> 0L
            type == Float::class.javaPrimitiveType -> 0f
            type == Double::class.javaPrimitiveType -> 0.0
            type == Short::class.javaPrimitiveType -> 0.toShort()
            type == Byte::class.javaPrimitiveType -> 0.toByte()
            type == Char::class.javaPrimitiveType -> '\u0000'
            else -> null
        }
    }

    private fun station(uuid: String): Station {
        return Station(
            uuid = uuid,
            name = "Station-$uuid",
            streamUrl = "https://example.com/$uuid",
        )
    }

}

/**
 * Test double for [SettingsRepository] backed by an in-memory [MutableStateFlow]
 * — avoids DataStore I/O and the legacy SharedPreferences migration in unit tests.
 */
private class FakeSettingsRepository : SettingsRepository(
    androidx.test.core.app.ApplicationProvider.getApplicationContext(),
) {
    private val state = MutableStateFlow(AppSettingsState.DEFAULTS)
    override val data = state

    // Synchronous read — for the fake, just return the current state.
    override fun initialSnapshotBlocking(): AppSettingsState = state.value

    fun update(transform: (AppSettingsState) -> AppSettingsState) {
        state.value = transform(state.value)
    }

    override suspend fun setLastStation(
        uuid: String?, name: String?, streamUrl: String?, faviconUrl: String?, country: String?,
    ) {
        state.value = state.value.copy(
            lastStationUuid = uuid,
            lastStationName = name,
            lastStationStreamUrl = streamUrl,
            lastStationFaviconUrl = faviconUrl,
            lastStationCountry = country,
        )
    }
}

private class FakeStationRepository : StationRepository {
    override fun searchStations(query: String) = flowOf(emptyList<Station>())
    override fun getTopStations() = flowOf(emptyList<Station>())
    override fun getStationsByCountry(countryCode: String) = flowOf(emptyList<Station>())
    override fun getStationsByTag(tag: String) = flowOf(emptyList<Station>())
    override suspend fun getStationVariants(station: Station): List<Station> = listOf(station)
    override suspend fun getSimilarStations(station: Station): List<Station> = emptyList()
    override fun getTags() = flowOf(emptyList<Genre>())
    override fun getCountries() = flowOf(emptyList<Country>())
    override suspend fun registerClick(stationUuid: String) = Unit
}

@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(
    private val dispatcher: TestDispatcher = StandardTestDispatcher(),
) : TestWatcher() {
    override fun starting(description: Description) {
        Dispatchers.setMain(dispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}
