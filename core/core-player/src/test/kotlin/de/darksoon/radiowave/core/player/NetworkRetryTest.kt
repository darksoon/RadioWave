// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player

import android.content.Context
import android.media.AudioManager
import android.os.Looper
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.model.PlayerError
import de.darksoon.radiowave.core.model.PlayerNotice
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.visualizer.AudioVisualizerTap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** A longer dead zone: every connection attempt fails at once until the fast retries are used up. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NetworkRetryTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val station = Station(uuid = "s1", name = "Radio Example", streamUrl = "https://example.test/live")
    private val controllers = mutableListOf<PlayerControllerImpl>()

    @After fun release() = controllers.forEach { it.release() }

    private fun createController(): PlayerControllerImpl {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return PlayerControllerImpl(
            context,
            PlaybackTestStations(),
            PlaybackTestSettings(),
            FakeCoverArtRepository(),
            AudioVisualizerTap(),
            PlaybackCoordinator(),
        ).also(controllers::add)
    }

    private fun networkError() =
        PlaybackException("no network", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)

    /** Plays, then loses the network until all fast attempts have failed. */
    private suspend fun TestScope.controllerWithoutNetwork(): PlayerControllerImpl {
        val controller = createController()
        controller.playStation(station)
        runCurrent()
        repeat(40) {
            if (controller.testIsNetworkRetryActive() || !controller.sessionPlayer()!!.playWhenReady) return controller
            controller.testPlayerError(networkError())
            runCurrent()
            if (controller.testIsNetworkRetryActive()) return controller
            advanceTimeBy(10_100L)
            runCurrent()
        }
        return controller
    }

    @Test fun `the car sees connecting while the app still tries, and the end once it gave up`() = runTest {
        val controller = createController()
        controller.playStation(station)
        runCurrent()
        val view = controller.ensureSessionView()
        val seen = mutableSetOf<Int>()
        val errors = mutableListOf<PlaybackException?>()
        view.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) { seen += playbackState }
            override fun onPlayerErrorChanged(error: PlaybackException?) { errors += error }
        })
        repeat(6) {
            // As after a failed attempt: the player itself is idle.
            controller.sessionPlayer()!!.stop()
            controller.testPlayerError(networkError())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Player.STATE_IDLE, controller.sessionPlayer()!!.playbackState)
            assertEquals(Player.STATE_BUFFERING, view.playbackState)
            if (!controller.testIsNetworkRetryActive()) {
                advanceTimeBy(10_100L)
                runCurrent()
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
        assertTrue(controller.testIsNetworkRetryActive())
        assertFalse(Player.STATE_IDLE in seen)
        assertTrue(errors.isEmpty())

        view.pause()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(controller.testIsNetworkRetryActive())
        assertEquals(Player.STATE_IDLE, view.playbackState)
    }

    @Test fun `the car does not see the stop between two stations`() = runTest {
        val controller = createController()
        controller.playStation(station)
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        val seen = mutableSetOf<Int>()
        controller.ensureSessionView().addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) { seen += playbackState }
        })
        controller.playStation(station.copy(uuid = "s2", streamUrl = "https://example.test/other"))
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(Player.STATE_IDLE in seen)
    }

    @Test fun `keeps waiting after the fast attempts and shows it`() = runTest {
        val controller = controllerWithoutNetwork()

        val state = controller.playerState.value
        assertTrue(controller.testIsNetworkRetryActive())
        assertEquals(PlayerError.NetworkError, state.error)
        assertEquals(PlayerNotice.WaitingForNetwork, state.notice)
        assertFalse(state.isPlaying || state.isLoading || state.isBuffering)
        controller.release()
    }

    @Test fun `tries again after 15 seconds and goes back to waiting on the next error`() = runTest {
        val controller = controllerWithoutNetwork()

        advanceTimeBy(15_100L)
        runCurrent()
        assertEquals(1, controller.testNetworkRetryRounds())
        assertNull(controller.playerState.value.error)
        assertTrue(controller.playerState.value.isLoading)

        controller.testPlayerError(networkError())
        assertTrue(controller.testIsNetworkRetryActive())
        assertFalse(controller.testIsReconnectPending())
        advanceTimeBy(15_100L)
        runCurrent()
        assertEquals(2, controller.testNetworkRetryRounds())
        controller.release()
    }

    @Test fun `returning network starts the station at once`() = runTest {
        val controller = controllerWithoutNetwork()

        controller.testHandleDefaultNetworkValidated(false)
        controller.testHandleDefaultNetworkValidated(true)
        advanceTimeBy(251L)
        runCurrent()

        assertNull(controller.playerState.value.error)
        assertTrue(controller.playerState.value.isLoading)
        assertTrue(controller.sessionPlayer()!!.playWhenReady)
        controller.release()
    }

    private fun PlayerControllerImpl.networkReturns(scope: TestScope) {
        testHandleDefaultNetworkValidated(false)
        testHandleDefaultNetworkValidated(true)
        scope.advanceTimeBy(20_000L)
        scope.runCurrent()
    }

    @Test fun `pause from outside while waiting ends it`() = runTest {
        val controller = controllerWithoutNetwork()

        controller.sessionPlayer()!!.pause()
        assertFalse(controller.testIsNetworkRetryActive())
        assertNull(controller.playerState.value.notice)
        controller.networkReturns(this)

        assertFalse(controller.sessionPlayer()!!.playWhenReady)
        assertFalse(controller.playerState.value.isLoading)
        controller.release()
    }

    @Test fun `stop and another app's sound end the waiting`() = runTest {
        val stopped = controllerWithoutNetwork()
        stopped.stop()
        stopped.networkReturns(this)
        assertNull(stopped.playerState.value.currentStation)
        assertEquals(Player.STATE_IDLE, stopped.sessionPlayer()!!.playbackState)
        stopped.release()

        val interrupted = controllerWithoutNetwork()
        interrupted.testHandleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        interrupted.networkReturns(this)
        assertFalse(interrupted.sessionPlayer()!!.playWhenReady)
        interrupted.release()
    }

    @Test fun `nothing starts during a phone call`() = runTest {
        val controller = controllerWithoutNetwork()

        controller.testHandleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        controller.networkReturns(this)
        assertFalse(controller.sessionPlayer()!!.playWhenReady)

        // Hung up: goes on as after any call.
        controller.testHandleAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(controller.sessionPlayer()!!.playWhenReady)
        controller.release()
    }

    @Test fun `a network that returns hours later does not start the radio`() = runTest {
        val controller = controllerWithoutNetwork()

        ShadowSystemClock.advanceBy(Duration.ofHours(3))
        controller.testHandleDefaultNetworkValidated(false)
        controller.testHandleDefaultNetworkValidated(true)
        advanceTimeBy(20_000L)
        runCurrent()

        assertFalse(controller.sessionPlayer()!!.playWhenReady)
        assertFalse(controller.testHoldsAudioFocus())
        assertEquals(PlayerError.NetworkError, controller.playerState.value.error)
        assertNull(controller.playerState.value.notice)
        controller.release()
    }

    @Test fun `gives up after the last round`() = runTest {
        val controller = controllerWithoutNetwork()
        repeat(60) {
            if (!controller.testIsNetworkRetryActive()) return@repeat
            advanceTimeBy(15_100L)
            runCurrent()
            controller.testPlayerError(networkError())
        }
        assertFalse(controller.testIsNetworkRetryActive())
        assertFalse(controller.sessionPlayer()!!.playWhenReady)
        assertEquals(PlayerError.NetworkError, controller.playerState.value.error)
        controller.release()
    }

    @Test fun `a permanent error does not wait for the network`() = runTest {
        val controller = createController()
        controller.playStation(station)
        runCurrent()
        repeat(8) {
            controller.testPlayerError(
                PlaybackException("404", null, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND),
            )
            runCurrent()
        }
        assertFalse(controller.testIsNetworkRetryActive())
        assertNull(controller.playerState.value.notice)
        controller.release()
    }

    @Test fun `network is watched again after pause or stop and another start`() = runTest {
        val controller = createController()
        controller.playStation(station)
        runCurrent()
        assertTrue(controller.testIsNetworkCallbackRegistered())

        controller.togglePlayPause()
        assertFalse(controller.testIsNetworkCallbackRegistered())
        controller.playStation(station.copy(uuid = "s2", streamUrl = "https://example.test/two"))
        runCurrent()
        assertTrue(controller.testIsNetworkCallbackRegistered())

        controller.stop()
        assertFalse(controller.testIsNetworkCallbackRegistered())
        controller.playStation(station)
        runCurrent()
        assertTrue(controller.testIsNetworkCallbackRegistered())
        controller.release()
    }

    @Test fun `play from the notification watches the network again`() = runTest {
        val controller = createController()
        controller.playStation(station)
        runCurrent()
        controller.testHandleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(controller.testIsNetworkCallbackRegistered())

        controller.sessionPlayer()!!.play()
        assertTrue(controller.testIsNetworkCallbackRegistered())
        controller.release()
    }
}
