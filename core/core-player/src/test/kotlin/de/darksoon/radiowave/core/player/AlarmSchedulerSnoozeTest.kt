// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player

import android.app.AlarmManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.model.AlarmSchedule
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class AlarmSchedulerSnoozeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val alarmManager = context.getSystemService(AlarmManager::class.java)
    private val shadowAlarms get() = shadowOf(alarmManager)

    private val now = Instant.parse("2026-12-21T06:00:20Z").toEpochMilli()

    @Before fun allowExactAlarms() = ShadowAlarmManager.setCanScheduleExactAlarms(true)

    @After fun reset() = ShadowAlarmManager.setCanScheduleExactAlarms(true)

    private fun requestCodeOf(alarm: ShadowAlarmManager.ScheduledAlarm) =
        shadowOf(alarm.operation).requestCode

    @Test fun `snooze registers a one-time alarm clock after the chosen minutes`() {
        val triggerAt = AlarmScheduler.snooze(context, minutes = 9, nowMs = now)

        assertEquals(Instant.parse("2026-12-21T06:09:00Z").toEpochMilli(), triggerAt)
        val alarm = shadowAlarms.scheduledAlarms.single()
        assertEquals(triggerAt, alarm.triggerAtMs)
        assertEquals(triggerAt, alarm.alarmClockInfo?.triggerTime)
        assertEquals(AlarmScheduler.SNOOZE_REQUEST_CODE, requestCodeOf(alarm))
        assertEquals(triggerAt, AlarmScheduler.snoozedUntil(context))
    }

    @Test fun `snooze intent is the alarm action marked as snooze`() {
        AlarmScheduler.snooze(context, minutes = 5, nowMs = now)
        val intent = shadowOf(shadowAlarms.scheduledAlarms.single().operation).savedIntent

        assertEquals(PlaybackServiceIntents.ACTION_ALARM, intent.action)
        assertTrue(intent.getBooleanExtra(PlaybackServiceIntents.EXTRA_SNOOZE, false))
        assertTrue(PlaybackServiceIntents.isTrusted(context, intent))
    }

    @Test fun `regular alarm intent is not a snooze`() {
        assertFalse(
            PlaybackServiceIntents.alarm(context).getBooleanExtra(PlaybackServiceIntents.EXTRA_SNOOZE, false),
        )
    }

    @Test fun `snooze and the regular alarm coexist and use different request codes`() {
        assertNotEquals(AlarmScheduler.REQUEST_CODE, AlarmScheduler.SNOOZE_REQUEST_CODE)
        val settings = AppSettingsState(
            alarmEnabled = true,
            alarmHour = 7,
            alarmMinute = 0,
            alarmDays = AlarmSchedule.DAYS_WEEKDAYS,
        )
        val berlinNow = ZonedDateTime.ofInstant(Instant.ofEpochMilli(now), ZoneId.of("Europe/Berlin"))
        val regular = AlarmScheduler.update(context, settings, berlinNow)
        val snooze = AlarmScheduler.snooze(context, minutes = 10, nowMs = now)

        val alarms = shadowAlarms.scheduledAlarms
        assertEquals(2, alarms.size)
        assertEquals(
            setOf(AlarmScheduler.REQUEST_CODE, AlarmScheduler.SNOOZE_REQUEST_CODE),
            alarms.map(::requestCodeOf).toSet(),
        )
        assertEquals(setOf(regular, snooze), alarms.map { it.triggerAtMs }.toSet())

        // Updating the regular alarm leaves the snooze alone…
        AlarmScheduler.update(context, settings.copy(alarmHour = 8), berlinNow)
        assertTrue(shadowAlarms.scheduledAlarms.any { requestCodeOf(it) == AlarmScheduler.SNOOZE_REQUEST_CODE })

        // …and cancelling the snooze leaves the regular alarm.
        AlarmScheduler.cancelSnooze(context)
        val left = shadowAlarms.scheduledAlarms.single()
        assertEquals(AlarmScheduler.REQUEST_CODE, requestCodeOf(left))
        assertNull(AlarmScheduler.snoozedUntil(context))
    }

    @Test fun `a new snooze replaces the pending one`() {
        AlarmScheduler.snooze(context, minutes = 5, nowMs = now)
        val second = AlarmScheduler.snooze(context, minutes = 15, nowMs = now + 5 * 60_000L)

        val alarm = shadowAlarms.scheduledAlarms.single()
        assertEquals(second, alarm.triggerAtMs)
        assertEquals(second, AlarmScheduler.snoozedUntil(context))
    }

    @Test fun `no snooze without the exact alarm access`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        assertNull(AlarmScheduler.snooze(context, minutes = 9, nowMs = now))
        assertTrue(shadowAlarms.scheduledAlarms.isEmpty())
        assertNull(AlarmScheduler.snoozedUntil(context))
    }

    @Test fun `restore re-registers a pending snooze after a reboot`() {
        val triggerAt = AlarmScheduler.snooze(context, minutes = 9, nowMs = now)!!
        // Reboot: AlarmManager forgot it, the stored time is still there.
        alarmManager.cancel(AlarmScheduler.snoozeOperation(context))
        assertTrue(shadowAlarms.scheduledAlarms.isEmpty())

        AlarmScheduler.restoreSnooze(context, nowMs = now + 60_000L)
        assertEquals(triggerAt, shadowAlarms.scheduledAlarms.single().triggerAtMs)
    }

    @Test fun `restore drops a snooze whose time has passed`() {
        val triggerAt = AlarmScheduler.snooze(context, minutes = 9, nowMs = now)!!
        alarmManager.cancel(AlarmScheduler.snoozeOperation(context))

        AlarmScheduler.restoreSnooze(context, nowMs = triggerAt + 1)
        assertTrue(shadowAlarms.scheduledAlarms.isEmpty())
        assertNull(AlarmScheduler.snoozedUntil(context))
    }
}
