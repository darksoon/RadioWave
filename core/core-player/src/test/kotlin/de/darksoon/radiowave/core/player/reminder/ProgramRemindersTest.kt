// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player.reminder

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.policy.StationDirectoryBlocklist
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.data.repository.ProgramReminderStore
import de.darksoon.radiowave.core.model.AlarmSchedule
import de.darksoon.radiowave.core.model.ProgramReminder
import de.darksoon.radiowave.core.player.AlarmScheduler
import de.darksoon.radiowave.core.player.PlaybackServiceIntents
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class ProgramRemindersTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val alarmManager = context.getSystemService(AlarmManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val store = FakeStore()
    private val berlin = ZoneId.of("Europe/Berlin")

    // Thursday
    private var now = ZonedDateTime.of(2026, 12, 24, 12, 0, 0, 0, berlin)
    private val fridayAtEight = ZonedDateTime.of(2026, 12, 25, 20, 0, 0, 0, berlin)
    private val reminders = ProgramReminders(context, store).also { it.now = { now } }

    private val alarms get() = shadowOf(alarmManager).scheduledAlarms
    private fun requestCode(alarm: ShadowAlarmManager.ScheduledAlarm) = shadowOf(alarm.operation).requestCode
    private fun ms(time: ZonedDateTime) = time.toInstant().toEpochMilli()

    @Before fun allow() {
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        shadowOf(context as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    @After fun reset() = ShadowAlarmManager.setCanScheduleExactAlarms(true)

    private fun reminder(id: String = "r", title: String = "Show", days: Int = AlarmSchedule.dayBit(DayOfWeek.FRIDAY)) =
        ProgramReminder(
            id = id,
            title = title,
            hour = 20,
            minute = 0,
            days = days,
            stationUuid = "station-$id",
            stationName = "1LIVE",
            streamUrl = "https://example.test/$id",
        )

    @Test fun `saving plans the next occurrence with a main and a backup alarm`() = runTest {
        val saved = reminders.save(reminder(title = "  Show "))
        assertEquals("Show", saved.title)
        assertEquals(ms(fridayAtEight), saved.plannedAtMs)
        assertEquals(
            setOf(ReminderAlarms.REQUEST_MAIN, ReminderAlarms.REQUEST_BACKUP),
            alarms.map(::requestCode).toSet(),
        )
        assertTrue(alarms.all { it.triggerAtMs == ms(fridayAtEight) })
        // Never shown as the device's next alarm.
        assertTrue(alarms.all { it.alarmClockInfo == null })
    }

    @Test fun `works without the exact alarm access`() = runTest {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        reminders.save(reminder())
        assertEquals(2, alarms.size)
        assertEquals(
            ReminderAlarms.WINDOW_MS,
            alarms.single { requestCode(it) == ReminderAlarms.REQUEST_MAIN }.windowLengthMs,
        )
    }

    @Test fun `a due reminder shows a plain notification with listen now`() = runTest {
        reminders.save(reminder())
        now = fridayAtEight
        reminders.sync()

        val shown = notifications.activeNotifications.single()
        assertEquals("r", shown.tag)
        assertEquals(ReminderNotices.CHANNEL_ID, shown.notification.channelId)
        assertEquals("Show", shown.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertTrue(shown.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString().endsWith("1LIVE"))
        assertNull(shown.notification.fullScreenIntent)

        val listen = shadowOf(shown.notification.actions.single().actionIntent)
        assertTrue(listen.isForegroundService)
        val intent = listen.savedIntent
        assertEquals(PlaybackServiceIntents.ACTION_PLAY_STATION, intent.action)
        assertEquals("station-r", intent.getStringExtra(PlaybackServiceIntents.EXTRA_STATION_UUID))
        assertEquals("https://example.test/r", intent.getStringExtra(PlaybackServiceIntents.EXTRA_STREAM_URL))
        assertEquals("r", intent.getStringExtra(PlaybackServiceIntents.EXTRA_REMINDER_ID))
        assertTrue(PlaybackServiceIntents.isTrusted(context, intent))

        // The next week is planned, and nothing repeats.
        assertTrue(alarms.all { it.triggerAtMs == ms(fridayAtEight.plusWeeks(1)) })
        ReminderNotices.dismiss(context, "r")
        reminders.sync()
        assertEquals(0, notifications.activeNotifications.size)
    }

    @Test fun `two reminders at once keep their own stations`() = runTest {
        reminders.save(reminder("a"))
        reminders.save(reminder("b", title = ""))
        now = fridayAtEight
        reminders.sync()

        val shown = notifications.activeNotifications.associateBy { it.tag }
        assertEquals(setOf("a", "b"), shown.keys)
        assertEquals("1LIVE", shown.getValue("b").notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        val stations = shown.mapValues { (_, value) ->
            shadowOf(value.notification.actions.single().actionIntent).savedIntent
                .getStringExtra(PlaybackServiceIntents.EXTRA_STATION_UUID)
        }
        assertEquals(mapOf("a" to "station-a", "b" to "station-b"), stations)
        assertNotEquals(
            shown.getValue("a").notification.actions.single().actionIntent,
            shown.getValue("b").notification.actions.single().actionIntent,
        )
    }

    @Test fun `switching off and deleting cancels the alarms`() = runTest {
        reminders.save(reminder("a"))
        reminders.save(reminder("b", days = AlarmSchedule.DAYS_NONE))

        // The one-time reminder comes first (today at eight).
        val today = ms(fridayAtEight.minusDays(1))
        assertTrue(alarms.all { it.triggerAtMs == today })
        reminders.setEnabled("b", false)
        assertTrue(alarms.all { it.triggerAtMs == ms(fridayAtEight) })
        reminders.delete("a")
        assertTrue(alarms.isEmpty())
        assertEquals(listOf("b"), store.reminders.value.map { it.id })

        reminders.setEnabled("b", true)
        assertTrue(store.reminders.value.single().enabled)
        assertTrue(alarms.all { it.triggerAtMs == today })
        assertEquals(2, alarms.size)
    }

    @Test fun `a finished one-time reminder stays in the list, switched off`() = runTest {
        reminders.save(reminder(days = AlarmSchedule.DAYS_NONE))
        now = fridayAtEight.minusDays(1).plusMinutes(4)
        reminders.sync()
        assertEquals(1, notifications.activeNotifications.size)
        assertFalse(store.reminders.value.single().enabled)
        assertNull(store.reminders.value.single().missedAtMs)
        assertTrue(alarms.isEmpty())
    }

    @Test fun `editing replaces the reminder`() = runTest {
        reminders.save(reminder())
        reminders.save(reminder().copy(hour = 21))
        assertEquals(1, store.reminders.value.size)
        assertTrue(alarms.all { it.triggerAtMs == ms(fridayAtEight.plusHours(1)) })
    }

    @Test fun `sync restores the alarms after a reboot`() = runTest {
        reminders.save(reminder())
        ReminderAlarms.register(context, null)
        assertTrue(alarms.isEmpty())
        reminders.sync()
        assertEquals(2, alarms.size)
    }

    @Test fun `without notifications nothing is shown and planning goes on`() = runTest {
        shadowOf(notifications).setNotificationsEnabled(false)
        assertFalse(ReminderNotices.canShow(context))
        reminders.save(reminder())
        now = fridayAtEight
        reminders.sync()
        assertEquals(0, notifications.activeNotifications.size)
        assertTrue(alarms.all { it.triggerAtMs == ms(fridayAtEight.plusWeeks(1)) })
    }

    @Test fun `a reminder of a blocked station is dropped`() = runTest {
        reminders.save(reminder().copy(stationUuid = StationDirectoryBlocklist.blockedUuids.first()))
        assertTrue(store.reminders.value.isEmpty())
        assertTrue(alarms.isEmpty())
    }

    @Test fun `the radio alarm is left alone`() = runTest {
        val settings = AppSettingsState(alarmEnabled = true, alarmHour = 7, alarmMinute = 0, alarmDays = AlarmSchedule.DAYS_ALL)
        val alarmAt = AlarmScheduler.update(context, settings, now)
        assertNotNull(alarmAt)
        reminders.save(reminder())
        assertEquals(3, alarms.size)
        reminders.delete("r")
        assertEquals(alarmAt, alarms.single().triggerAtMs)

        reminders.save(reminder())
        AlarmScheduler.update(context, settings.copy(alarmEnabled = false), now)
        assertEquals(
            setOf(ReminderAlarms.REQUEST_MAIN, ReminderAlarms.REQUEST_BACKUP),
            alarms.map(::requestCode).toSet(),
        )
    }

    @Test fun `a one-time reminder that could not be shown is marked as missed`() = runTest {
        shadowOf(notifications).setNotificationsEnabled(false)
        reminders.save(reminder(days = AlarmSchedule.DAYS_NONE))
        now = fridayAtEight.minusDays(1)
        reminders.sync()
        assertFalse(store.reminders.value.single().enabled)
        assertEquals(ms(now), store.reminders.value.single().missedAtMs)

        reminders.setEnabled("r", true)
        assertNull(store.reminders.value.single().missedAtMs)
    }

    @Test fun `a failed read does not delete the reminders`() = runTest {
        reminders.save(reminder())
        // What the real store delivers when the file can't be read at that moment.
        val failing = object : ProgramReminderStore by store {
            override val reminders = MutableStateFlow<List<ProgramReminder>>(emptyList())
        }
        ProgramReminders(context, failing).also { it.now = { now } }.sync()
        assertEquals(listOf("r"), store.reminders.value.map { it.id })
    }

    private class FakeStore : ProgramReminderStore {
        override val hasUnreadable = MutableStateFlow(false)
        override suspend fun discardUnreadable() = Unit
        override val reminders = MutableStateFlow<List<ProgramReminder>>(emptyList())
        override suspend fun update(transform: (List<ProgramReminder>) -> List<ProgramReminder>) {
            reminders.value = transform(reminders.value)
        }
    }
}
