// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder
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

    @Test fun `alarm sets the media volume and restore gives the previous one back`() {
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

    @Test fun `a volume the user changed is kept`() {
        setVolume(2)
        AlarmVolumeStore.apply(context, 50)
        setVolume(max - 1)

        AlarmVolumeStore.restore(context)
        assertEquals(max - 1, volume())
        // The record is gone: a second restore changes nothing either.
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

    /** Media plays on [type] now, whose own volume is [volume]. */
    private fun output(type: Int, volume: Int) {
        val device = AudioDeviceInfoBuilder.newBuilder().setType(type).build()
        shadowOf(audio).setOutputDevices(listOf(device))
        setVolume(volume)
    }

    private val headphones = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
    private val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER

    @Test fun `headphones gone while it rings, the speaker gets loud enough and its own volume back`() {
        output(headphones, 2)
        AlarmVolumeStore.apply(context, 50)
        output(speaker, 0)
        AlarmVolumeStore.onOutputChanged(context)
        assertEquals(half(), volume())
        AlarmVolumeStore.restore(context)
        assertEquals(0, volume())

        // The headphones are still at the alarm's level: given back once they are in use again.
        output(headphones, half())
        AlarmVolumeStore.onOutputChanged(context, ringing = false)
        assertEquals(2, volume())
        // Only once.
        setVolume(half())
        AlarmVolumeStore.onOutputChanged(context, ringing = false)
        assertEquals(half(), volume())
    }

    @Test fun `headphones gone and back while it rings, both get their own volume back`() {
        output(headphones, 2)
        AlarmVolumeStore.apply(context, 50)
        output(speaker, 1)
        AlarmVolumeStore.onOutputChanged(context)
        output(headphones, half())
        AlarmVolumeStore.onOutputChanged(context)
        AlarmVolumeStore.restore(context)
        assertEquals(2, volume())
        output(speaker, half())
        AlarmVolumeStore.onOutputChanged(context, ringing = false)
        assertEquals(1, volume())
    }

    @Test fun `headphones connected while it rings keep their volume`() {
        output(speaker, 1)
        AlarmVolumeStore.apply(context, 50)
        output(headphones, 2)
        AlarmVolumeStore.onOutputChanged(context, disconnected = false)
        assertEquals(2, volume())

        // And gone again: the speaker rings at the alarm's level, not at that of the headphones.
        output(speaker, 0)
        AlarmVolumeStore.onOutputChanged(context)
        assertEquals(half(), volume())
        AlarmVolumeStore.restore(context)
        assertEquals(0, volume())
    }

    @Test fun `headphones gone, a second Bluetooth device gets loud enough too`() {
        output(headphones, 2)
        AlarmVolumeStore.apply(context, 50)
        output(AudioDeviceInfo.TYPE_BLE_SPEAKER, 0)
        AlarmVolumeStore.onOutputChanged(context)
        assertEquals(half(), volume())
        AlarmVolumeStore.restore(context)
        assertEquals(0, volume())
    }

    @Test fun `a leftover call entry of a Bluetooth device is not the output`() {
        output(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, 1)
        assertFalse(AlarmVolumeStore.isOnExternalOutput(context))
        output(headphones, 1)
        assertTrue(AlarmVolumeStore.isOnExternalOutput(context))
    }

    @Test fun `a new output that is loud enough, or no alarm, stays untouched`() {
        setVolume(1)
        AlarmVolumeStore.onOutputChanged(context)
        assertEquals(1, volume())
        output(headphones, 2)
        AlarmVolumeStore.apply(context, 50)
        output(speaker, max)
        AlarmVolumeStore.onOutputChanged(context)
        assertEquals(max, volume())
        AlarmVolumeStore.restore(context)
        assertEquals(max, volume())
    }

    @Test fun `alarm sound - headphones do not matter and a lowered volume stays`() {
        output(headphones, 2)
        audio.setStreamVolume(alarm, 1, 0)
        AlarmVolumeStore.apply(context, 100, alarm)
        audio.setStreamVolume(alarm, 2, 0)
        output(speaker, 2)
        AlarmVolumeStore.onOutputChanged(context)
        assertEquals(2, alarmVolume())
    }

    @Test fun `restore without a record changes nothing`() {
        setVolume(3)
        AlarmVolumeStore.restore(context)
        assertEquals(3, volume())
    }

    // ---- alarm volume (station as an alarm sound, Android 17) ----

    private val alarm = AudioManager.STREAM_ALARM
    private fun alarmVolume() = audio.getStreamVolume(alarm)

    @Test fun `alarm sound - only the alarm volume changes and comes back`() {
        setVolume(3)
        audio.setStreamVolume(alarm, 1, 0)
        AlarmVolumeStore.apply(context, 100, alarm)
        assertEquals(audio.getStreamMaxVolume(alarm), alarmVolume())
        assertEquals(3, volume())

        AlarmVolumeStore.restore(context)
        assertEquals(1, alarmVolume())
        assertEquals(3, volume())
    }

    @Test fun `alarm sound - a volume the user changed is kept`() {
        audio.setStreamVolume(alarm, 1, 0)
        AlarmVolumeStore.apply(context, 100, alarm)
        audio.setStreamVolume(alarm, 3, 0)
        AlarmVolumeStore.restore(context)
        assertEquals(3, alarmVolume())
    }

    @Test fun `a record about the media volume is settled before the alarm volume is used`() {
        setVolume(2)
        audio.setStreamVolume(alarm, 1, 0)
        AlarmVolumeStore.apply(context, 100)
        AlarmVolumeStore.apply(context, 100, alarm)
        assertEquals(2, volume())
        AlarmVolumeStore.restore(context)
        assertEquals(1, alarmVolume())
    }

    @Test fun `process ended during the alarm - the next start gives the volume back`() {
        audio.setStreamVolume(alarm, 1, 0)
        AlarmVolumeStore.apply(context, 100, alarm)
        AlarmVolumeStore.restoreLeftover(context)
        assertEquals(1, alarmVolume())
    }

    @Test fun `process ended while snoozing - the record stays for the snoozed alarm`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        audio.setStreamVolume(alarm, 1, 0)
        AlarmVolumeStore.apply(context, 100, alarm)
        assertNotNull(AlarmScheduler.snooze(context, 9))
        AlarmVolumeStore.restoreLeftover(context)
        assertEquals(audio.getStreamMaxVolume(alarm), alarmVolume())

        AlarmScheduler.cancelSnooze(context)
        assertEquals(1, alarmVolume())
    }

    @Test fun `the fallback tone is raised to a minimum and still given back`() {
        val max = audio.getStreamMaxVolume(alarm)
        audio.setStreamVolume(alarm, max, 0)
        AlarmVolumeStore.apply(context, 10, alarm)
        AlarmVolumeStore.raiseForTone(context, 0.5f)
        assertEquals((max * 0.5f).toInt(), alarmVolume())
        AlarmVolumeStore.restore(context)
        assertEquals(max, alarmVolume())
    }

    @Test fun `the fallback tone respects a volume the user changed`() {
        audio.setStreamVolume(alarm, 2, 0)
        AlarmVolumeStore.apply(context, 100, alarm)
        audio.setStreamVolume(alarm, 1, 0)
        AlarmVolumeStore.raiseForTone(context, 0.9f)
        assertEquals(1, alarmVolume())
    }
}
