// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The alarm's station as an alarm sound (Android 17) and the way back to a media sound. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmSoundTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val alarmStation = Station(uuid = "alarm", name = "Alarm", streamUrl = "https://example.test/alarm")
    private val other = Station(uuid = "other", name = "Other", streamUrl = "https://example.test/other")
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

    @Before fun android17() {
        AlarmSound.neededForTest = true
        audio.setStreamVolume(AudioManager.STREAM_ALARM, 2, 0)
    }

    @After fun reset() {
        controller.release()
        AlarmSound.neededForTest = null
        AlarmSound.inUse = false
        AlarmSound.restoreVolumeAfterwards = false
    }

    private fun usage() = (controller.sessionPlayer() as ExoPlayer).audioAttributes.usage
    private fun focusUsage() = shadowOf(audio).lastAudioFocusRequest.audioFocusRequest.audioAttributes.usage
    private fun alarmVolume() = audio.getStreamVolume(AudioManager.STREAM_ALARM)
    private fun alarmMax() = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)

    /** What Android 17 does to media sound of an app nobody has touched. */
    private fun mediaSoundRefused(refused: Boolean) = shadowOf(audio).setNextFocusRequestResponse(
        if (refused) AudioManager.AUDIOFOCUS_REQUEST_FAILED else AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
    )

    private suspend fun alarmPlays() {
        AlarmVolumeStore.apply(context, 100, AudioManager.STREAM_ALARM)
        controller.enterAlarmSound(alarmStation.uuid)
        controller.playStation(alarmStation)
    }

    @Test fun `player and focus of the alarm are alarm sounds`() = runTest {
        alarmPlays()
        assertEquals(C.USAGE_ALARM, usage())
        assertEquals(AudioAttributes.USAGE_ALARM, focusUsage())
        controller.release()
    }

    @Test fun `older versions keep the media sound`() = runTest {
        AlarmSound.neededForTest = false
        controller.enterAlarmSound(alarmStation.uuid)
        controller.playStation(alarmStation)
        assertEquals(C.USAGE_MEDIA, usage())
        assertEquals(AudioAttributes.USAGE_MEDIA, focusUsage())
        controller.release()
    }

    @Test fun `older versions use the alarm sound when it is asked for`() = runTest {
        AlarmSound.neededForTest = false
        controller.enterAlarmSound(alarmStation.uuid, force = true)
        controller.playStation(alarmStation)
        assertEquals(C.USAGE_ALARM, usage())
        controller.stop()
        assertEquals(C.USAGE_MEDIA, usage())
        controller.release()
    }

    @Test fun `off or snooze ends the alarm sound, the next start is media`() = runTest {
        alarmPlays()
        controller.stop()
        assertEquals(C.USAGE_MEDIA, usage())
        assertFalse(AlarmSound.inUse)

        controller.playStation(alarmStation)
        assertEquals(AudioAttributes.USAGE_MEDIA, focusUsage())
        controller.release()
    }

    @Test fun `pause ends the alarm sound`() = runTest {
        alarmPlays()
        controller.sessionPlayer()!!.pause()
        assertEquals(C.USAGE_MEDIA, usage())
        controller.release()
    }

    @Test fun `another station is a media sound`() = runTest {
        alarmPlays()
        controller.playStation(other)
        assertEquals(C.USAGE_MEDIA, usage())
        assertEquals(AudioAttributes.USAGE_MEDIA, focusUsage())
        controller.release()
    }

    @Test fun `alarm over and media allowed - back to media, volume restored`() = runTest {
        alarmPlays()
        AlarmVolumeStore.restore(context)
        assertEquals("not while it still plays loudly as an alarm", alarmMax(), alarmVolume())

        controller.onAlarmOver()
        runCurrent()
        assertEquals(C.USAGE_MEDIA, usage())
        assertEquals(2, alarmVolume())
        controller.release()
    }

    @Test fun `alarm over but nobody touched the phone - goes on until the app is opened`() = runTest {
        alarmPlays()
        AlarmVolumeStore.restore(context)
        mediaSoundRefused(true)
        controller.onAlarmOver()
        assertEquals(C.USAGE_ALARM, usage())
        assertEquals(alarmMax(), alarmVolume())
        assertTrue(controller.sessionPlayer()!!.playWhenReady)

        mediaSoundRefused(false)
        controller.onAppVisible()
        assertEquals(C.USAGE_MEDIA, usage())
        assertEquals(2, alarmVolume())
        controller.release()
    }

    @Test fun `opening the app while the alarm rings changes nothing`() = runTest {
        alarmPlays()
        controller.onAppVisible()
        assertEquals(C.USAGE_ALARM, usage())
        controller.release()
    }

    @Test fun `a phone call in between keeps the alarm sound for the time after it`() = runTest {
        alarmPlays()
        controller.testHandleAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        // The watch over the alarm sees a paused radio and ends the alarm.
        AlarmVolumeStore.restore(context)
        controller.onAlarmOver()
        assertEquals(C.USAGE_ALARM, usage())

        controller.testHandleAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(controller.sessionPlayer()!!.playWhenReady)
        assertEquals(C.USAGE_ALARM, usage())
        controller.release()
    }

    @Test fun `a running station becomes an alarm sound and back`() = runTest {
        controller.playStation(alarmStation)
        assertEquals(C.USAGE_MEDIA, usage())
        controller.enterAlarmSound(alarmStation.uuid)
        assertEquals(C.USAGE_ALARM, usage())
        controller.pauseForExternalPlayback()
        assertEquals(C.USAGE_MEDIA, usage())
        controller.release()
    }
}
