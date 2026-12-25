// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player

import android.content.Context
import android.media.AudioManager
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.model.PlayerError
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.visualizer.AudioVisualizerTap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** Another station is chosen while a phone call holds the audio focus: that one plays afterwards. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StationChangeDuringCallTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val audio = shadowOf(context.getSystemService(AudioManager::class.java))
    private val a = Station(uuid = "a", name = "A", streamUrl = "https://example.test/a")
    private val b = Station(uuid = "b", name = "B", streamUrl = "https://example.test/b")
    private val controller by lazy {
        PlayerControllerImpl(
            context,
            PlaybackTestStations(),
            PlaybackTestSettings(),
            FakeCoverArtRepository(),
            AudioVisualizerTap(),
            PlaybackCoordinator(),
        )
    }

    @After fun release() {
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        controller.release()
    }

    private val player get() = controller.sessionPlayer()!!
    private fun loadedUrl() = player.currentMediaItem?.localConfiguration?.uri?.toString()
    private fun shownStation() = controller.playerState.value.currentStation?.uuid

    private suspend fun TestScope.focus(change: Int) {
        controller.testHandleAudioFocusChange(change)
        runCurrent()
    }

    /** [a] plays, then the phone rings; Android answers requests during the call with [answer]. */
    private suspend fun TestScope.callWhilePlaying(answer: Int = AudioManager.AUDIOFOCUS_REQUEST_DELAYED) {
        controller.playStation(a)
        runCurrent()
        assertTrue(player.playWhenReady)
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(player.playWhenReady)
        audio.setNextFocusRequestResponse(answer)
    }

    private suspend fun TestScope.hangUp() {
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        focus(AudioManager.AUDIOFOCUS_GAIN)
    }

    private fun assertPlays(station: Station) {
        assertEquals(station.uuid, shownStation())
        assertEquals("shown is ${station.name}, heard is", station.streamUrl, loadedUrl())
        assertTrue(player.playWhenReady)
    }

    @Test fun `without a change the station goes on after the call`() = runTest {
        callWhilePlaying()
        hangUp()
        assertPlays(a)
        controller.release()
    }

    /** Counts new connections of the current entry from now on. */
    private fun countReconnects(): () -> Int {
        var count = 0
        player.addListener(
            object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) count++
                }
            },
        )
        return { count }
    }

    @Test fun `after a long call the station is connected again and live`() = runTest {
        callWhilePlaying()
        val reconnects = countReconnects()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        hangUp()
        assertEquals(1, reconnects())
        assertPlays(a)
        controller.release()
    }

    @Test fun `answering late does not make a long call look short`() = runTest {
        callWhilePlaying()
        val reconnects = countReconnects()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(20))
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        hangUp()
        assertEquals(1, reconnects())
        assertPlays(a)
        controller.release()
    }

    @Test fun `a short interruption goes on seamlessly`() = runTest {
        callWhilePlaying()
        val reconnects = countReconnects()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
        hangUp()
        assertEquals(0, reconnects())
        assertPlays(a)
        controller.release()
    }

    @Test fun `after a long pause play in the app goes on live`() = runTest {
        controller.playStation(a)
        runCurrent()
        controller.togglePlayPause()
        runCurrent()
        assertFalse(player.playWhenReady)
        val reconnects = countReconnects()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        controller.togglePlayPause()
        runCurrent()
        assertEquals(1, reconnects())
        assertPlays(a)
        controller.release()
    }

    @Test fun `after a long pause play from notification, car or headset goes on live`() = runTest {
        controller.playStation(a)
        runCurrent()
        player.pause()
        runCurrent()
        val reconnects = countReconnects()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        player.play()
        runCurrent()
        assertEquals(1, reconnects())
        assertPlays(a)
        controller.release()
    }

    @Test fun `a short pause goes on seamlessly`() = runTest {
        controller.playStation(a)
        runCurrent()
        controller.togglePlayPause()
        runCurrent()
        val reconnects = countReconnects()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
        controller.togglePlayPause()
        runCurrent()
        assertEquals(0, reconnects())
        assertPlays(a)
        controller.release()
    }

    @Test fun `another station after a long pause connects only once`() = runTest {
        controller.playStation(a)
        runCurrent()
        controller.togglePlayPause()
        runCurrent()
        val reconnects = countReconnects()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        controller.playStation(b)
        runCurrent()
        assertEquals(1, reconnects())
        assertPlays(b)
        controller.release()
    }

    @Test fun `the car's queue survives the new connection after a long call`() = runTest {
        controller.playStation(a)
        runCurrent()
        player.addMediaItems(0, listOf(MediaItem.fromUri(b.streamUrl)))
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        val reconnects = countReconnects()
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
        hangUp()
        assertEquals(1, reconnects())
        assertPlays(a)
        assertEquals(2, player.mediaItemCount)
        assertEquals(1, player.currentMediaItemIndex)
        controller.release()
    }

    @Test fun `a station chosen in the app plays after the call`() = runTest {
        callWhilePlaying()
        controller.playStation(b)
        runCurrent()
        assertFalse("silent during the call", player.playWhenReady)
        assertEquals(b.streamUrl, loadedUrl())
        hangUp()
        assertPlays(b)
        controller.release()
    }

    @Test fun `previous in the notification plays after the call`() = runTest {
        controller.playStation(b)
        runCurrent()
        callWhilePlaying()
        controller.playPreviousStation()
        runCurrent()
        assertFalse(player.playWhenReady)
        hangUp()
        assertPlays(b)
        controller.release()
    }

    @Test fun `play in the notification during the call waits for its end`() = runTest {
        callWhilePlaying()
        controller.playStation(b)
        runCurrent()
        player.play()
        runCurrent()
        assertFalse(player.playWhenReady)
        hangUp()
        assertPlays(b)
        controller.release()
    }

    @Test fun `the car's queue is kept and plays the chosen entry`() = runTest {
        callWhilePlaying()
        controller.playStation(b)
        runCurrent()
        // As AutoQueuePlaylist does right after the start.
        player.addMediaItems(0, listOf(MediaItem.fromUri(a.streamUrl)))
        runCurrent()
        assertFalse(player.playWhenReady)
        hangUp()
        assertPlays(b)
        assertEquals(2, player.mediaItemCount)
        controller.release()
    }

    @Test fun `answering the call is a second loss and does not cancel the start`() = runTest {
        callWhilePlaying()
        controller.playStation(b)
        runCurrent()
        focus(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        hangUp()
        assertPlays(b)
        controller.release()
    }

    @Test fun `pause during the call - nothing starts by itself, play then starts the chosen station`() = runTest {
        callWhilePlaying()
        controller.playStation(b)
        runCurrent()
        controller.pauseForExternalPlayback()
        hangUp()
        assertFalse(player.playWhenReady)

        controller.togglePlayPause()
        runCurrent()
        assertPlays(b)
        controller.release()
    }

    @Test fun `play from the session after a pause starts the chosen station`() = runTest {
        callWhilePlaying()
        controller.playStation(b)
        runCurrent()
        controller.pauseForExternalPlayback()
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        player.play()
        runCurrent()
        assertPlays(b)
        controller.release()
    }

    @Test fun `after a permanent loss only the user starts the chosen station`() = runTest {
        callWhilePlaying()
        controller.playStation(b)
        runCurrent()
        focus(AudioManager.AUDIOFOCUS_LOSS)
        hangUp()
        assertFalse(player.playWhenReady)
        assertFalse("still connecting", controller.playerState.value.isLoading)

        controller.togglePlayPause()
        runCurrent()
        assertPlays(b)
        controller.release()
    }

    @Test fun `refused focus - the old station is not heard under the new name`() = runTest {
        callWhilePlaying(answer = AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        controller.playStation(b)
        runCurrent()
        assertEquals(PlayerError.AudioBusy, controller.playerState.value.error)
        assertFalse(player.playWhenReady)
        hangUp()
        assertPlays(b)
        controller.release()
    }

    @Test fun `refused focus while a station plays silences it`() = runTest {
        controller.playStation(a)
        runCurrent()
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        controller.playStation(b)
        runCurrent()
        assertFalse(player.playWhenReady)
        assertEquals(b.streamUrl, loadedUrl())
        controller.release()
    }
}
