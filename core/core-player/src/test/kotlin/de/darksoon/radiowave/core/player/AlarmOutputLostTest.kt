// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.util.ReflectionHelpers

/** Headphones that switch off pause the radio, but never the ringing alarm. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmOutputLostTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val audio = shadowOf(context.getSystemService(AudioManager::class.java))
    private val headphones = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build()
        .also {
            // The builder leaves the role open; a real output is a sink (AudioPort.ROLE_SINK).
            val port = ReflectionHelpers.getField<Any>(it, "mPort")
            ReflectionHelpers.setField(port, "mRole", 2)
        }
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

    @After fun release() = controller.release()

    private val player get() = controller.sessionPlayer()!!

    private suspend fun TestScope.playOverHeadphones() {
        assertTrue(headphones.isSink)
        audio.setOutputDevices(listOf(headphones))
        controller.playStation(a)
        runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(player.playWhenReady)
    }

    private fun TestScope.headphonesOff() {
        audio.removeOutputDevice(headphones, true)
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
    }

    @Test fun `the radio pauses`() = runTest {
        playOverHeadphones()
        headphonesOff()
        assertFalse(player.playWhenReady)
        controller.release()
    }

    @Test fun `the alarm rings on`() = runTest {
        controller.onAlarmStarting()
        playOverHeadphones()
        headphonesOff()
        assertTrue(player.playWhenReady)
        controller.release()
    }

    @Test fun `after the alarm the radio pauses again`() = runTest {
        controller.onAlarmStarting()
        playOverHeadphones()
        controller.onAlarmOver()
        headphonesOff()
        assertFalse(player.playWhenReady)
        controller.release()
    }

    @Test fun `previous returns the station it goes back to`() = runTest {
        assertNull(controller.playPreviousStation())
        controller.playStation(a)
        runCurrent()
        controller.playStation(b)
        runCurrent()
        assertEquals(a, controller.playPreviousStation())
        runCurrent()
        assertEquals("a", controller.playerState.value.currentStation?.uuid)
        controller.release()
    }

    @Test fun `previous plays the stream picked for now, or nothing when overtaken`() = runTest {
        controller.playStation(a)
        runCurrent()
        controller.playStation(b)
        runCurrent()
        controller.playPreviousStation { null }
        runCurrent()
        assertEquals("b", controller.playerState.value.currentStation?.uuid)

        controller.playStation(a)
        runCurrent()
        controller.playPreviousStation { it.copy(streamUrl = "https://example.test/b-low") }
        runCurrent()
        assertEquals("https://example.test/b-low", controller.playerState.value.currentStation?.streamUrl)
        controller.release()
    }
}
