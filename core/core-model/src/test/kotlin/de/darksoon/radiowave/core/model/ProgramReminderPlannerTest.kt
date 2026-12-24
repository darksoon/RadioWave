// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgramReminderPlannerTest {
    private val berlin = ZoneId.of("Europe/Berlin")
    private val friday = AlarmSchedule.dayBit(DayOfWeek.FRIDAY)

    private fun at(mo: Int, d: Int, h: Int, mi: Int, y: Int = 2026, zone: ZoneId = berlin) =
        ZonedDateTime.of(y, mo, d, h, mi, 0, 0, zone)

    private fun ms(time: ZonedDateTime) = time.toInstant().toEpochMilli()

    private fun reminder(id: String = "r", hour: Int = 20, minute: Int = 0, days: Int = friday) = ProgramReminder(
        id = id,
        title = "Show",
        hour = hour,
        minute = minute,
        days = days,
        stationUuid = "s",
        stationName = "1LIVE",
        streamUrl = "https://example.org/s",
    )

    private fun evaluate(reminder: ProgramReminder, now: ZonedDateTime) =
        ProgramReminderPlanner.evaluate(listOf(reminder), now)

    @Test
    fun `weekly reminder is due at its time and moves on a week`() {
        // Thursday 24.12.2026
        val armed = ProgramReminderPlanner.arm(reminder(), at(12, 24, 12, 0))
        assertEquals(ms(at(12, 25, 20, 0)), armed.plannedAtMs)
        assertEquals("2026-12-25", armed.plannedDate)

        val before = evaluate(armed, at(12, 25, 19, 59))
        assertTrue(before.due.isEmpty())
        assertEquals(ms(at(12, 25, 20, 0)), before.nextAtMs)

        val plan = evaluate(armed, at(12, 25, 20, 0))
        assertEquals(listOf(armed), plan.due)
        assertEquals(ms(at(1, 1, 20, 0, y = 2027)), plan.nextAtMs)
        assertTrue(plan.reminders.single().enabled)
    }

    @Test
    fun `evaluating again does not show a reminder twice`() {
        val now = at(12, 25, 20, 0)
        val first = evaluate(ProgramReminderPlanner.arm(reminder(), at(12, 24, 12, 0)), now)
        val second = ProgramReminderPlanner.evaluate(first.reminders, now)
        assertTrue(second.due.isEmpty())
        assertEquals(first.reminders, second.reminders)
    }

    @Test
    fun `one-time reminder switches itself off`() {
        val armed = ProgramReminderPlanner.arm(reminder(days = 0), at(12, 24, 21, 0))
        assertEquals("2026-12-25", armed.plannedDate)
        val plan = evaluate(armed, at(12, 25, 20, 3))
        assertEquals(listOf(armed), plan.due)
        assertNull(plan.nextAtMs)
        with(plan.reminders.single()) {
            assertFalse(enabled)
            assertNull(plannedDate)
            assertNull(plannedAtMs)
            assertNull(missedAtMs)
        }
    }

    @Test
    fun `a late delivery still counts for a while`() {
        val armed = ProgramReminderPlanner.arm(reminder(), at(12, 24, 12, 0))
        assertEquals(1, evaluate(armed, at(12, 25, 21, 30)).due.size)

        val tooLate = evaluate(armed, at(12, 25, 21, 31))
        assertTrue(tooLate.due.isEmpty())
        assertEquals(ms(at(1, 1, 20, 0, y = 2027)), tooLate.nextAtMs)
    }

    @Test
    fun `a one-time reminder missed for good is switched off and marked`() {
        val armed = ProgramReminderPlanner.arm(reminder(days = 0), at(12, 24, 21, 0))
        val plan = evaluate(armed, at(12, 28, 8, 0))
        assertTrue(plan.due.isEmpty())
        with(plan.reminders.single()) {
            assertFalse(enabled)
            assertEquals(armed.plannedAtMs, missedAtMs)
        }
        // The mark stays until the reminder is used again or switched off by the user.
        assertEquals(plan.reminders, ProgramReminderPlanner.evaluate(plan.reminders, at(12, 29, 8, 0)).reminders)
        assertNull(ProgramReminderPlanner.arm(plan.reminders.single(), at(12, 29, 8, 0)).missedAtMs)
    }

    @Test
    fun `switched off reminders are left alone`() {
        val off = ProgramReminderPlanner.disarm(ProgramReminderPlanner.arm(reminder(), at(12, 24, 12, 0)))
        val plan = evaluate(off, at(12, 25, 20, 0))
        assertTrue(plan.due.isEmpty())
        assertNull(plan.nextAtMs)
        assertEquals(listOf(off), plan.reminders)
    }

    @Test
    fun `the next moment is the earliest of all reminders, two can be due at once`() {
        val now = at(12, 24, 12, 0)
        val all = listOf(
            ProgramReminderPlanner.arm(reminder("a"), now),
            ProgramReminderPlanner.arm(reminder("b"), now),
            ProgramReminderPlanner.arm(reminder("c", hour = 18, days = AlarmSchedule.DAYS_ALL), now),
        )
        assertEquals(ms(at(12, 24, 18, 0)), ProgramReminderPlanner.evaluate(all, now).nextAtMs)
        assertEquals(listOf("a", "b"), ProgramReminderPlanner.evaluate(all, at(12, 25, 20, 0)).due.map { it.id })
    }

    @Test
    fun `daylight saving keeps the wall-clock time`() {
        val sunday = AlarmSchedule.dayBit(DayOfWeek.SUNDAY)
        // Clocks go forward on 28.03.2027 and back on 31.10.2027.
        val spring = ProgramReminderPlanner.arm(reminder(days = sunday), at(3, 21, 20, 0, y = 2027))
        assertEquals(ms(at(3, 28, 20, 0, y = 2027)), spring.plannedAtMs)
        val autumn = ProgramReminderPlanner.arm(reminder(days = sunday), at(10, 24, 20, 0, y = 2027))
        assertEquals(ms(at(10, 31, 20, 0, y = 2027)), autumn.plannedAtMs)
        // 167 and 169 hours instead of 168.
        assertEquals(167 * 3_600_000L, spring.plannedAtMs!! - ms(at(3, 21, 20, 0, y = 2027)))
        assertEquals(169 * 3_600_000L, autumn.plannedAtMs!! - ms(at(10, 24, 20, 0, y = 2027)))
    }

    @Test
    fun `a time that does not exist in spring moves by the gap`() {
        val once = ProgramReminderPlanner.arm(reminder(hour = 2, minute = 30, days = 0), at(3, 27, 12, 0, y = 2027))
        assertEquals("2027-03-28", once.plannedDate)
        assertEquals(ms(at(3, 28, 3, 30, y = 2027)), once.plannedAtMs)
        assertEquals(once, evaluate(once, at(3, 27, 13, 0, y = 2027)).reminders.single())
    }

    @Test
    fun `another time zone moves reminders to its local time`() {
        val newYork = ZoneId.of("America/New_York")
        val weekly = ProgramReminderPlanner.arm(reminder(), at(12, 24, 12, 0))
        val once = ProgramReminderPlanner.arm(reminder(days = 0), at(12, 24, 21, 0))
        val now = at(12, 25, 8, 0, zone = newYork)
        val expected = ms(at(12, 25, 20, 0, zone = newYork))
        assertEquals(expected, evaluate(weekly, now).nextAtMs)
        assertEquals(expected, evaluate(once, now).nextAtMs)
    }

    @Test
    fun `a one-time reminder skipped by travelling east keeps its moment`() {
        val once = ProgramReminderPlanner.arm(reminder(days = 0), at(12, 25, 12, 0))
        // 19:00 in Berlin is 03:00 of the next day in Tokyo.
        val now = at(12, 25, 19, 0).withZoneSameInstant(ZoneId.of("Asia/Tokyo"))
        val plan = evaluate(once, now)
        assertTrue(plan.due.isEmpty())
        assertEquals(ms(at(12, 25, 20, 0)), plan.nextAtMs)
    }

    @Test
    fun `a repeating reminder skipped by travelling east keeps its moment once`() {
        val daily = ProgramReminderPlanner.arm(reminder(days = AlarmSchedule.DAYS_ALL), at(12, 25, 12, 0))
        // 19:30 in Berlin becomes 20:30 in Helsinki.
        val helsinki = ZoneId.of("Europe/Helsinki")
        val arrived = evaluate(daily, at(12, 25, 19, 30).withZoneSameInstant(helsinki))
        assertTrue(arrived.due.isEmpty())
        assertEquals(ms(at(12, 25, 20, 0)), arrived.nextAtMs)

        // Looked at again meanwhile (app start): nothing changes.
        val again = ProgramReminderPlanner.evaluate(
            arrived.reminders,
            at(12, 25, 19, 40).withZoneSameInstant(helsinki),
        )
        assertEquals(arrived.reminders, again.reminders)

        val fired = ProgramReminderPlanner.evaluate(again.reminders, at(12, 25, 20, 0).withZoneSameInstant(helsinki))
        assertEquals(1, fired.due.size)
        assertEquals(ms(at(12, 26, 20, 0, zone = helsinki)), fired.nextAtMs)
    }

    @Test
    fun `a weekly reminder skipped by travelling far east keeps its moment`() {
        val weekly = ProgramReminderPlanner.arm(reminder(), at(12, 24, 12, 0))
        // Friday 19:00 in Berlin is already Saturday in Tokyo.
        val plan = evaluate(weekly, at(12, 25, 19, 0).withZoneSameInstant(ZoneId.of("Asia/Tokyo")))
        assertEquals(ms(at(12, 25, 20, 0)), plan.nextAtMs)
    }

    @Test
    fun `a clock set back plans the earlier occurrence again`() {
        val armed = ProgramReminderPlanner.arm(reminder(), at(12, 26, 12, 0))
        assertEquals(ms(at(12, 25, 20, 0)), evaluate(armed, at(12, 24, 12, 0)).nextAtMs)
    }

    @Test
    fun `an enabled reminder without a plan is planned`() {
        assertEquals(ms(at(12, 25, 20, 0)), evaluate(reminder(), at(12, 24, 12, 0)).nextAtMs)
        assertEquals(ms(at(12, 24, 20, 0)), evaluate(reminder(days = 0), at(12, 24, 12, 0)).nextAtMs)
    }

    @Test
    fun `the station copy keeps what playback and the policy check need`() {
        val station = Station(
            uuid = "u",
            name = "N",
            streamUrl = "https://example.org/u",
            homepageUrl = "https://example.org",
            faviconUrl = "https://example.org/i.png",
            country = "Germany",
            countryCode = "DE",
            addedAt = 1L,
        )
        assertEquals(station, reminder().withStation(station).toStation().copy(addedAt = 1L))
    }
}
