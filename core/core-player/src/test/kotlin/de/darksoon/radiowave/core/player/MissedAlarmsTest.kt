// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.data.update.InstalledApp
import de.darksoon.radiowave.core.model.AlarmSchedule
import de.darksoon.radiowave.core.model.MissedAlarmReason
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class MissedAlarmsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val notifications get() = shadowOf(context.getSystemService(NotificationManager::class.java))

    private val minute = 60_000L
    private val hour = 60 * minute
    private val trigger = Instant.parse("2026-12-21T06:00:00Z").toEpochMilli()

    @Before fun setUp() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        MissedAlarms.notifyInline = true
    }

    @After fun reset() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        MissedAlarms.dismiss(context)
        MissedAlarms.clearPlan(context)
        MissedAlarms.notifyInline = false
    }

    /** Planned one hour ahead, same boot (#3), elapsed 10 h. */
    private fun plan(registered: Boolean = true) =
        MissedAlarms.recordPlan(context, trigger, registered, trigger - hour, 10 * hour, 3)

    private fun checkAt(sinceTrigger: Long, report: Boolean = true) = MissedAlarms.checkPrevious(
        context,
        report = report,
        nowWallMs = trigger + sinceTrigger,
        nowElapsedMs = 11 * hour + sinceTrigger,
        bootCount = 3,
    )

    @Test fun `alarm that did not ring is reported once with a notification`() {
        plan()

        assertEquals(MissedAlarmReason.NOT_FIRED, checkAt(20 * minute))

        val missed = MissedAlarms.missed(context)
        assertNotNull(missed)
        assertEquals(trigger, missed!!.triggerAtMs)
        assertEquals(MissedAlarmReason.NOT_FIRED, missed.reason)
        assertNotNull(notifications.getNotification(MissedAlarms.NOTIFICATION_ID))
        // The plan was judged: a second check finds nothing new.
        assertNull(MissedAlarms.loadPlan(context))
        assertNull(checkAt(30 * minute))
    }

    @Test fun `alarm that rang is not reported`() {
        plan()
        MissedAlarms.recordFired(context, trigger + 1_000)

        assertNull(checkAt(20 * minute))
        assertNull(MissedAlarms.missed(context))
        assertNull(notifications.getNotification(MissedAlarms.NOTIFICATION_ID))
    }

    @Test fun `alarm switched off meanwhile is not reported`() {
        plan()

        assertNull(checkAt(20 * minute, report = false))
        assertNull(MissedAlarms.missed(context))
    }

    @Test fun `late ring withdraws the miss reported moments before`() {
        plan()
        checkAt(12 * minute)
        assertNotNull(MissedAlarms.missed(context))

        MissedAlarms.recordFired(context, trigger + 13 * minute)

        assertNull(MissedAlarms.missed(context))
        assertNull(notifications.getNotification(MissedAlarms.NOTIFICATION_ID))
    }

    @Test fun `an old miss stays when a later alarm rings`() {
        plan()
        checkAt(20 * minute)

        MissedAlarms.recordFired(context, trigger + 24 * hour)

        assertNotNull(MissedAlarms.missed(context))
    }

    @Test fun `dismiss removes hint and notification`() {
        plan()
        checkAt(20 * minute)

        MissedAlarms.dismiss(context)

        assertNull(MissedAlarms.missed(context))
        assertNull(notifications.getNotification(MissedAlarms.NOTIFICATION_ID))
    }

    @Test fun `update stores the registered plan`() {
        val settings = AppSettingsState(alarmEnabled = true, alarmHour = 7, alarmMinute = 0, alarmDays = AlarmSchedule.DAYS_ALL)
        val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(trigger - hour), ZoneId.of("Europe/Berlin"))

        val registered = AlarmScheduler.update(context, settings, now)

        val stored = MissedAlarms.loadPlan(context)
        assertNotNull(stored)
        assertEquals(registered, stored!!.triggerAtMs)
        assertTrue(stored.registered)
    }

    @Test fun `update from a version without plans stores the plan and reports nothing`() {
        // 1.0.23 stored no plan; MY_PACKAGE_REPLACED / BOOT_COMPLETED run update().
        assertNull(MissedAlarms.loadPlan(context))
        val settings = AppSettingsState(alarmEnabled = true, alarmHour = 7, alarmMinute = 0, alarmDays = AlarmSchedule.DAYS_ALL)
        val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(trigger - hour), ZoneId.of("Europe/Berlin"))

        AlarmScheduler.update(context, settings, now)

        assertNotNull(MissedAlarms.loadPlan(context))
        assertNull(MissedAlarms.missed(context))
        assertNull(notifications.getNotification(MissedAlarms.NOTIFICATION_ID))
    }

    @Test fun `update without exact alarm access remembers the wanted alarm as not registered`() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        val settings = AppSettingsState(alarmEnabled = true, alarmHour = 7, alarmMinute = 0, alarmDays = AlarmSchedule.DAYS_ALL)
        val now = ZonedDateTime.ofInstant(Instant.ofEpochMilli(trigger - hour), ZoneId.of("Europe/Berlin"))

        assertNull(AlarmScheduler.update(context, settings, now))

        val stored = MissedAlarms.loadPlan(context)
        assertNotNull(stored)
        assertFalse(stored!!.registered)
    }

    @Test fun `update with the alarm off forgets the plan`() {
        plan()

        AlarmScheduler.update(context, AppSettingsState(alarmEnabled = false))

        assertNull(MissedAlarms.loadPlan(context))
    }

    @Test fun `app start right after a silent alarm keeps it and reports it later`() {
        plan()
        // App opened 5 minutes after the alarm time: too early to judge…
        assertNull(checkAt(5 * minute))
        // …and the app plans tomorrow's alarm right away.
        MissedAlarms.recordPlan(context, trigger + 24 * hour, true, trigger + 5 * minute, 11 * hour + 5 * minute, 3)

        assertEquals(MissedAlarmReason.NOT_FIRED, checkAt(20 * minute))
        assertEquals(trigger, MissedAlarms.missed(context)?.triggerAtMs)
        // Tomorrow's plan is untouched.
        assertEquals(trigger + 24 * hour, MissedAlarms.loadPlan(context)?.triggerAtMs)
    }

    @Test fun `pending alarm that still rings late is not reported`() {
        plan()
        checkAt(5 * minute)
        MissedAlarms.recordFired(context, trigger + 6 * minute, 11 * hour + 6 * minute, 3)

        assertNull(checkAt(20 * minute))
        assertNull(MissedAlarms.missed(context))
    }

    @Test fun `next ring reports a pending alarm that never rang`() {
        plan()
        checkAt(5 * minute)

        MissedAlarms.recordFired(context, trigger + 23 * hour, 11 * hour + 23 * hour, 3)

        assertEquals(trigger, MissedAlarms.missed(context)?.triggerAtMs)
    }

    @Test fun `unregistered alarm is reported as not allowed`() {
        plan(registered = false)

        assertEquals(MissedAlarmReason.NOT_ALLOWED, checkAt(20 * minute))
    }

    /** "What's new" recognizes 1.0.24 and later by this file (InstalledApp in core-data). */
    @Test fun `every app start leaves the trace file, also with the alarm off`() {
        val trace = File(context.applicationInfo.dataDir, InstalledApp.TRACE_OF_1_0_24)
        trace.delete()
        AlarmScheduler.update(context, AppSettingsState(alarmEnabled = false))
        // Written in the background by SharedPreferences.apply().
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!trace.exists() && System.nanoTime() < deadline) Thread.sleep(20)
        assertTrue(trace.exists())
    }
}
