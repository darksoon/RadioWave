// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.content.Context
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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

    @Test fun `restore without a record changes nothing`() {
        setVolume(3)
        AlarmVolumeStore.restore(context)
        assertEquals(3, volume())
    }
}
