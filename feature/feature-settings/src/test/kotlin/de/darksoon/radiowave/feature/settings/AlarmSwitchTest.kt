// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.settings

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.player.AlarmScheduler
import de.darksoon.radiowave.core.player.AlarmVolumeStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmSwitchTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val alarms get() = shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms
    private val stored = mutableListOf<Boolean>()

    @Before fun snoozing() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 2, 0)
        AlarmVolumeStore.apply(context, 100)
        AlarmScheduler.snooze(context, 9)
        notifications.notify(AlarmScheduler.SNOOZE_NOTIFICATION_ID, Notification())
    }

    @Test fun `switching the alarm off ends a pending snooze`() = runTest {
        switchAlarm(context, false) { stored += it }

        assertEquals(listOf(false), stored)
        assertNull(AlarmScheduler.snoozedUntil(context))
        assertTrue(alarms.isEmpty())
        assertTrue(shadowOf(notifications).allNotifications.isEmpty())
        assertEquals(2, audio.getStreamVolume(AudioManager.STREAM_MUSIC))
    }

    @Test fun `switching the alarm on keeps a pending snooze`() = runTest {
        switchAlarm(context, true) { stored += it }

        assertEquals(listOf(true), stored)
        assertNotNull(AlarmScheduler.snoozedUntil(context))
        assertEquals(1, alarms.size)
        assertEquals(1, shadowOf(notifications).allNotifications.size)
    }
}
