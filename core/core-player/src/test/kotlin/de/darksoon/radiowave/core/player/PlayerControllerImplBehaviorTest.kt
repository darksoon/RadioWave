// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.visualizer.AudioVisualizerTap
import android.media.AudioManager
import androidx.media3.common.PlaybackException
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.model.Country
import de.darksoon.radiowave.core.model.Genre
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.RewindState
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerControllerImplBehaviorTest {
    private val controllers = mutableListOf<PlayerControllerImpl>()

    @org.junit.After fun releaseControllers() = controllers.forEach { it.release() }

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `togglePlayPause without initialized player keeps default state`() = runTest {
        val controller = createController(stations = emptyList())

        controller.togglePlayPause()
        runCurrent()

        assertEquals(PlayerState(), controller.playerState.value)
    }

    @Test
    fun `playNextStation with empty pool keeps station null`() = runTest {
        val controller = createController(stations = emptyList())

        controller.playNextStation()
        runCurrent()

        assertNull(controller.playerState.value.currentStation)
    }

    @Test
    fun `pause on output removal when playing and last external route gone`() = runTest {
        val controller = createController(stations = emptyList())

        val shouldPause = controller.shouldPauseOnAudioOutputRemoval(
            wasPlaying = true,
            externalOutputRemoved = true,
            externalOutputStillConnected = false,
        )

        assertEquals(true, shouldPause)
    }

    @Test
    fun `keep playing when another external output is still connected`() = runTest {
        val controller = createController(stations = emptyList())

        val shouldPause = controller.shouldPauseOnAudioOutputRemoval(
            wasPlaying = true,
            externalOutputRemoved = true,
            externalOutputStillConnected = true,
        )

        assertEquals(false, shouldPause)
    }

    @Test
    fun `do not pause when nothing was playing`() = runTest {
        val controller = createController(stations = emptyList())

        val shouldPause = controller.shouldPauseOnAudioOutputRemoval(
            wasPlaying = false,
            externalOutputRemoved = true,
            externalOutputStillConnected = false,
        )

        assertEquals(false, shouldPause)
    }

    @Test
    fun `do not pause when removed device was not an external output`() = runTest {
        val controller = createController(stations = emptyList())

        val shouldPause = controller.shouldPauseOnAudioOutputRemoval(
            wasPlaying = true,
            externalOutputRemoved = false,
            externalOutputStillConnected = false,
        )

        assertEquals(false, shouldPause)
    }

    @Test
    fun `playNextStation with available pool selects station`() = runTest {
        val stations = listOf(
            Station(uuid = "a", name = "A", streamUrl = "https://example.com/a"),
            Station(uuid = "b", name = "B", streamUrl = "https://example.com/b"),
        )
        val controller = createController(stations = stations)

        controller.playNextStation()
        runCurrent()

        assertNotNull(controller.playerState.value.currentStation)
    }

    @Test
    fun `stop leaves the reused player audible after a mute`() = runTest {
        val controller = createController(stations = emptyList())
        controller.ensureSessionPlayer()

        controller.toggleMute()
        assertEquals(0f, controller.testPlayerVolume())
        assertEquals(true, controller.playerState.value.isMuted)

        controller.stop()

        assertEquals(false, controller.playerState.value.isMuted)
        assertEquals(1f, controller.testPlayerVolume())
    }

    @Test
    fun `immediately granted audio focus lifts an earlier duck`() = runTest {
        val controller = createController(stations = emptyList())
        controller.ensureSessionPlayer()

        controller.testHandleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(0.25f, controller.testPlayerVolume())

        assertTrue(controller.testRequestAudioFocusGranted())

        assertEquals(1f, controller.testPlayerVolume())
    }

    @Test
    fun `pausing while ducked does not leave the next play at 25 percent`() = runTest {
        val controller = createController(stations = emptyList())
        controller.ensureSessionPlayer()

        controller.testHandleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        // Pause abandons focus and clears the duck flag, but used to keep volume at 0.25.
        controller.pauseForExternalPlayback()
        assertTrue(controller.testRequestAudioFocusGranted())

        assertEquals(1f, controller.testPlayerVolume())
    }

    @Test
    fun `granted focus keeps a user mute while lifting the duck`() = runTest {
        val controller = createController(stations = emptyList())
        controller.ensureSessionPlayer()
        controller.toggleMute()

        // Muted players are never ducked, so the grant must leave volume at 0.
        controller.testHandleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertTrue(controller.testRequestAudioFocusGranted())

        assertEquals(0f, controller.testPlayerVolume())
    }

    // FIX 2026-11-01: navigation prompts mute instead of pausing the live stream.
    @Test
    fun `navigation setting mutes during a duck request and never pauses`() = runTest {
        val settings = PlaybackTestSettings().apply { update { it.copy(pauseForNavigation = true) } }
        val controller = createController(stations = emptyList(), settings = settings)
        controller.ensureSessionPlayer()
        runCurrent()

        controller.testHandleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertEquals(0f, controller.testPlayerVolume())

        controller.testHandleAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertEquals(1f, controller.testPlayerVolume())
    }

    @Test
    fun `flat preset keeps the equalizer out of the audio chain`() = runTest {
        val controller = createController(stations = emptyList())
        controller.ensureSessionPlayer()
        runCurrent()

        assertFalse(controller.testIsEqualizerAttached())
    }

    // Android 17: focus requested from the background can be refused.
    @Test
    fun `session play without focus pauses and reports refused focus`() = runTest {
        val controller = createController(stations = emptyList())
        val player = controller.ensureSessionPlayer()
        controller.testSetPlayerState(PlayerState(currentStation = Station(uuid = "s", name = "Radio", streamUrl = "https://example.test/s")))
        val audioManager = ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSystemService(AudioManager::class.java)
        org.robolectric.Shadows.shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        player.play()

        assertFalse(player.playWhenReady)
        assertFalse(controller.testHoldsAudioFocus())
        assertNotNull(controller.playerState.value.error)
        assertFalse(controller.playerState.value.isLoading)
    }

    @Test
    fun `session play after a permanent focus loss asks for focus again`() = runTest {
        val controller = createController(stations = emptyList())
        val player = controller.ensureSessionPlayer()
        assertTrue(controller.testRequestAudioFocusGranted())
        controller.testHandleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(controller.testHoldsAudioFocus())

        player.play()

        assertTrue(player.playWhenReady)
        assertTrue(controller.testHoldsAudioFocus())
    }

    // Rewind -------------------------------------------------------------------------------

    private val rewindStation = Station(uuid = "r", name = "Radio", streamUrl = "https://127.0.0.1:1/live", codec = "MP3")

    private fun rewindFolder() =
        java.io.File(ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir, "timeshift")

    @Test
    fun `with rewinding off a start never touches the buffer`() = runTest {
        val controller = createController(stations = emptyList())
        controller.playStation(rewindStation)
        runCurrent()

        controller.rewindBy(-10_000L)
        controller.returnToLive()

        assertEquals(RewindState(), controller.rewindState.value)
        assertFalse(rewindFolder().exists())
        assertEquals(0, controller.playerState.value.jumpCount)
        assertEquals(1, controller.sessionPlayer()?.mediaItemCount)
        controller.stop()
    }

    @Test
    fun `rewinding prepares with the station and ends with it`() = runTest {
        val settings = PlaybackTestSettings().apply { update { it.copy(rewindEnabled = true) } }
        val controller = createController(stations = emptyList(), settings = settings)
        controller.playStation(rewindStation)
        runCurrent()
        assertEquals(RewindState.Status.PREPARING, controller.rewindState.value.status)

        controller.stop()
        assertEquals(RewindState.Status.OFF, controller.rewindState.value.status)
    }

    @Test
    fun `the radio alarm starts without the buffer even when rewinding is on`() = runTest {
        val settings = PlaybackTestSettings().apply { update { it.copy(rewindEnabled = true) } }
        val controller = createController(stations = emptyList(), settings = settings)
        controller.playStation(rewindStation, allowRewind = false)
        runCurrent()

        assertEquals(RewindState.Status.OFF, controller.rewindState.value.status)
        controller.stop()
    }

    @Test
    fun `a station with another format plays on and says so`() = runTest {
        val settings = PlaybackTestSettings().apply { update { it.copy(rewindEnabled = true) } }
        val controller = createController(stations = emptyList(), settings = settings)
        controller.playStation(rewindStation.copy(codec = "OGG"))
        runCurrent()

        assertEquals(RewindState.Status.UNSUPPORTED, controller.rewindState.value.status)
        assertEquals(1, controller.sessionPlayer()?.mediaItemCount)
        controller.stop()
    }

    @Test
    fun `switching it on leaves the radio alarm and other formats alone`() = runTest {
        listOf(rewindStation to false, rewindStation.copy(codec = "OGG") to true).forEach { (station, allowed) ->
            val settings = PlaybackTestSettings()
            val controller = createController(stations = emptyList(), settings = settings)
            controller.playStation(station, allowRewind = allowed)
            runCurrent()
            val running = controller.sessionPlayer()?.currentMediaItem

            settings.update { it.copy(rewindEnabled = true) }
            runCurrent()

            // The very same item: the stream was not started again.
            assertSame(running, controller.sessionPlayer()?.currentMediaItem)
            assertEquals(
                if (allowed) RewindState.Status.UNSUPPORTED else RewindState.Status.OFF,
                controller.rewindState.value.status,
            )
            controller.stop()
        }
    }

    @Test
    fun `off or not possible, errors and pauses are handled as without rewinding`() = runTest {
        listOf(false to "MP3", true to "HLS").forEach { (enabled, codec) ->
            val settings = PlaybackTestSettings().apply { update { it.copy(rewindEnabled = enabled) } }
            val controller = createController(stations = emptyList(), settings = settings)
            controller.playStation(rewindStation.copy(codec = codec))
            runCurrent()

            controller.testPlayerError(
                PlaybackException("no network", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED),
            )
            assertTrue(controller.testIsReconnectPending())
            controller.togglePlayPause()
            assertFalse(controller.testIsReconnectPending())
            controller.togglePlayPause()
            controller.rewindBy(-10_000L)
            controller.returnToLive()

            assertTrue(controller.sessionPlayer()!!.playWhenReady)
            assertEquals(0, controller.playerState.value.jumpCount)
            assertFalse(controller.playerState.value.isReplay)
            assertFalse(rewindFolder().exists())
            controller.stop()
        }
    }

    @Test
    fun `without audio focus for the next station the running one keeps its buffer`() = runTest {
        val settings = PlaybackTestSettings().apply { update { it.copy(rewindEnabled = true) } }
        val controller = createController(stations = emptyList(), settings = settings)
        controller.playStation(rewindStation)
        runCurrent()
        val audioManager = ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSystemService(AudioManager::class.java)
        shadowOf(audioManager).setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        controller.playStation(rewindStation.copy(uuid = "other", streamUrl = "https://127.0.0.1:1/other"))
        runCurrent()

        assertEquals(RewindState.Status.PREPARING, controller.rewindState.value.status)
        controller.stop()
    }

    private fun createController(
        stations: List<Station>,
        settings: PlaybackTestSettings = PlaybackTestSettings(),
    ): PlayerControllerImpl {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        return PlayerControllerImpl(
            context = context,
            stationRepository = LocalStationRepositoryFake(stations),
            settingsRepository = settings,
            coverArtRepository = FakeCoverArtRepository(),
            visualizerTap = AudioVisualizerTap(),
            playbackCoordinator = PlaybackCoordinator(),
        ).also(controllers::add)
    }
}

private class LocalStationRepositoryFake(
    private val stations: List<Station>,
) : StationRepository {
    override fun searchStations(query: String): Flow<List<Station>> = flowOf(emptyList())
    override fun getTopStations(): Flow<List<Station>> = flowOf(stations)
    override fun getStationsByCountry(countryCode: String): Flow<List<Station>> = flowOf(emptyList())
    override fun getStationsByTag(tag: String): Flow<List<Station>> = flowOf(emptyList())
    override suspend fun getStationVariants(station: Station): List<Station> = listOf(station)
    override suspend fun getSimilarStations(station: Station): List<Station> = emptyList()
    override fun getTags(): Flow<List<Genre>> = flowOf(emptyList())
    override fun getCountries(): Flow<List<Country>> = flowOf(emptyList())
    override suspend fun registerClick(stationUuid: String) = Unit
}
