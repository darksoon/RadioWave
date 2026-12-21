// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player

import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.model.AppSettings
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.preload.PreloadedRedirects
import de.darksoon.radiowave.core.player.visualizer.AudioVisualizerTap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Controller-level checks for 1.0.24: HLS/Ogg titles reach the same state as ICY titles, and
 * a station that ran dry repeatedly starts with the larger buffer.
 */
@UnstableApi
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerRobustnessTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val controllers = mutableListOf<PlayerControllerImpl>()
    private val settings = PlaybackTestSettings()
    private var elapsedMs = 1_000_000L
    private var wallMs = 1_700_000_000_000L
    private val health = StreamHealthStore.inMemory(elapsedClock = { elapsedMs }, wallClock = { wallMs })

    @After fun release() = controllers.forEach { it.release() }

    private fun createController(): PlayerControllerImpl {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        return PlayerControllerImpl(
            context,
            PlaybackTestStations(),
            settings,
            FakeCoverArtRepository(),
            AudioVisualizerTap(),
            PlaybackCoordinator(),
            PreloadedRedirects(),
            health,
        ).also(controllers::add)
    }

    private val station = Station(uuid = "s1", name = "Radio Example", streamUrl = "https://example.test/live.m3u8")

    @Test fun `hls id3 title runs through the ICY pipeline into the player state`() = runTest {
        val controller = createController()
        controller.testSetPlayerState(PlayerState(currentStation = station, isPlaying = true))

        controller.testOnInStreamMetadata(
            Metadata(TextInformationFrame("TIT2", null, listOf("Song")), TextInformationFrame("TPE1", null, listOf("Band"))),
        )

        val meta = controller.playerState.value.metadata
        assertEquals("Song", meta?.title)
        assertEquals("Band", meta?.artist)
        assertEquals("Band - Song", meta?.rawTitle)
    }

    @Test fun `ogg vorbis comment title reaches the player state`() = runTest {
        val controller = createController()
        controller.testSetPlayerState(PlayerState(currentStation = station, isPlaying = true))

        controller.testOnInStreamMetadata(Metadata(VorbisComment("TITLE", "Song"), VorbisComment("ARTIST", "Band")))

        assertEquals("Song", controller.playerState.value.metadata?.title)
        assertEquals("Band", controller.playerState.value.metadata?.artist)
    }

    @Test fun `metadata without a title leaves the state alone`() = runTest {
        val controller = createController()
        controller.testSetPlayerState(PlayerState(currentStation = station, isPlaying = true))

        controller.testOnInStreamMetadata(Metadata(VorbisComment("ENCODER", "libopus")))

        assertNull(controller.playerState.value.metadata)
    }

    @Test fun `station with two rebuffers in ten minutes starts with the large buffer`() {
        // Timeshift guard (on by default) already means LARGE; test the plain medium profile.
        settings.update { it.copy(timeshiftGuard = false, bufferProfile = AppSettings.BUFFER_MEDIUM) }
        val controller = createController()
        assertEquals(AppSettings.BUFFER_MEDIUM, controller.testSelectedBufferProfile("s1"))

        health.recordRebuffer("s1")
        elapsedMs += 5 * 60_000L
        health.recordRebuffer("s1")

        assertEquals(AppSettings.BUFFER_LARGE, controller.testSelectedBufferProfile("s1"))
        // Other stations keep the user's profile.
        assertEquals(AppSettings.BUFFER_MEDIUM, controller.testSelectedBufferProfile("s2"))
    }
}
