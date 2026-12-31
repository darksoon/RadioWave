// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.visualizer.AudioVisualizerTap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Android Auto's queue is a real playlist: the player must never run ahead of the shown station. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QueueItemChangeTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val a = Station(uuid = "a", name = "A", streamUrl = "https://example.test/a")
    private val b = Station(uuid = "b", name = "B", streamUrl = "https://example.test/b")
    private val controller by lazy {
        PlayerControllerImpl(
            ApplicationProvider.getApplicationContext<Context>(),
            PlaybackTestStations(),
            PlaybackTestSettings(),
            FakeCoverArtRepository(),
            AudioVisualizerTap(),
            PlaybackCoordinator(),
        )
    }

    @After fun release() = controller.release()

    private fun item(station: Station) = MediaItem.Builder().setMediaId(station.uuid).setUri(station.streamUrl).build()

    private fun playedUrl() = controller.sessionPlayer()!!.currentMediaItem?.localConfiguration?.uri.toString()

    @Test fun `moving to the next entry without a listener brings the shown station back`() = runTest {
        controller.playStation(a)
        runCurrent()
        val player = controller.sessionPlayer()!!
        player.setMediaItems(listOf(item(a), item(b)), 0, 0L)

        player.seekToNextMediaItem()
        runCurrent()

        assertEquals("a", controller.playerState.value.currentStation?.uuid)
        assertEquals(a.streamUrl, playedUrl())
        assertTrue(player.playWhenReady)
        controller.release() // ends its timers before runTest drains the scheduler
    }

    @Test fun `connecting the station again keeps its neighbours`() = runTest {
        controller.playStation(b)
        runCurrent()
        val player = controller.sessionPlayer()!!
        val c = Station(uuid = "c", name = "C", streamUrl = "https://example.test/c")
        val queued = item(b).buildUpon().setMediaId("station:b").build()
        player.setMediaItems(listOf(item(a), queued, item(c)), 1, 0L)

        // Paused, then lost: play connects it again.
        player.pause()
        player.stop()
        controller.togglePlayPause()
        runCurrent()

        assertEquals(3, player.mediaItemCount)
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals("station:b", player.currentMediaItem?.mediaId)
        assertEquals(b.streamUrl, playedUrl())
        controller.release()
    }

    @Test fun `next and previous are offered in the car with a single station`() = runTest {
        controller.playStation(a)
        runCurrent()
        val view = controller.ensureSessionView()
        assertFalse(view.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        controller.setAutomotivePerformanceModeEnabled(true)
        runCurrent()
        val inCar = controller.ensureSessionView()
        assertTrue(inCar.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
        assertTrue(inCar.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS))
        controller.release()
    }

    @Test fun `a picked entry starts as the shown station`() = runTest {
        var picked: String? = null
        controller.setOnQueueItemSelectedListener { mediaId ->
            picked = mediaId
            true
        }
        controller.playStation(a)
        runCurrent()
        controller.sessionPlayer()!!.setMediaItems(listOf(item(a), item(b)), 0, 0L)

        controller.sessionPlayer()!!.seekToDefaultPosition(1)
        runCurrent()
        assertEquals("b", picked)

        controller.playStation(b)
        runCurrent()
        assertEquals("b", controller.playerState.value.currentStation?.uuid)
        assertEquals(b.streamUrl, playedUrl())
        controller.release()
    }

    @Test fun `a paused player stays paused`() = runTest {
        controller.playStation(a)
        runCurrent()
        val player = controller.sessionPlayer()!!
        player.setMediaItems(listOf(item(a), item(b)), 0, 0L)
        player.pause()

        player.seekToNextMediaItem()
        runCurrent()

        assertEquals(a.streamUrl, playedUrl())
        assertFalse(player.playWhenReady)
        controller.release()
    }
}
