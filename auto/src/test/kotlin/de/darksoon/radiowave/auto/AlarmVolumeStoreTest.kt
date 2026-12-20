// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.player.AlarmScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmVolumeStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val music = AudioManager.STREAM_MUSIC
    private val max get() = audio.getStreamMaxVolume(music)

    private fun volume() = audio.getStreamVolume(music)
    private fun setVolume(v: Int) = audio.setStreamVolume(music, v, 0)
    private fun half() = Math.round(max * 0.5f).coerceIn(1, max)

    @Test fun `alarm sets the media volume and off restores the previous one`() {
        setVolume(2)
        AlarmVolumeStore.apply(context, 50)
        assertEquals(half(), volume())

        AlarmVolumeStore.restore(context)
        assertEquals(2, volume())
    }

    @Test fun `alarm also lowers a louder media volume`() {
        setVolume(max)
        AlarmVolumeStore.apply(context, 50)
        assertEquals(half(), volume())
        AlarmVolumeStore.restore(context)
        assertEquals(max, volume())
    }

    @Test fun `a volume the user changed is kept on off`() {
        setVolume(2)
        AlarmVolumeStore.apply(context, 50)
        setVolume(max - 1)

        AlarmVolumeStore.restore(context)
        assertEquals(max - 1, volume())
        // The record is gone: a second "off" changes nothing either.
        setVolume(half())
        AlarmVolumeStore.restore(context)
        assertEquals(half(), volume())
    }

    @Test fun `snooze keeps the volume from before the first alarm`() {
        setVolume(1)
        AlarmVolumeStore.apply(context, 50)
        // Snoozed, then the snooze rings with the volume untouched.
        AlarmVolumeStore.apply(context, 50)
        AlarmVolumeStore.restore(context)
        assertEquals(1, volume())
    }

    @Test fun `cleared record leaves the volume as it is`() {
        setVolume(3)
        AlarmVolumeStore.apply(context, 100)
        assertEquals(max, volume())
        AlarmVolumeStore.clear(context)
        AlarmVolumeStore.restore(context)
        assertEquals(max, volume())
    }

    @Test fun `off in the snooze notification ends the snooze and restores the volume`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        setVolume(2)
        AlarmVolumeStore.apply(context, 50)
        val triggerAt = AlarmScheduler.snooze(context, 9)
        assertEquals(triggerAt, AlarmScheduler.snoozedUntil(context))

        AlarmActionReceiver().onReceive(
            context,
            Intent(context, AlarmActionReceiver::class.java).setAction(AlarmActionReceiver.ACTION_CANCEL_SNOOZE),
        )

        assertNull(AlarmScheduler.snoozedUntil(context))
        assertTrue(shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.isEmpty())
        assertEquals(2, volume())
    }

    @Test fun `receiver ignores other actions`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        AlarmScheduler.snooze(context, 9)
        AlarmActionReceiver().onReceive(context, Intent("something.else"))
        assertTrue(AlarmScheduler.snoozedUntil(context) != null)
    }
}
