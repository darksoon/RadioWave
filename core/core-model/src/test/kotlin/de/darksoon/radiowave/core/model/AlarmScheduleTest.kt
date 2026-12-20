// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class AlarmScheduleTest {
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int) = ZonedDateTime.of(y, mo, d, h, mi, 0, 0, berlin)

    @Test
    fun `one-time alarm later today`() {
        // Monday 21.12.2026 06:00
        val next = AlarmSchedule.nextTrigger(at(2026, 12, 21, 6, 0), 7, 30, AlarmSchedule.DAYS_NONE)
        assertEquals(at(2026, 12, 21, 7, 30), next)
    }

    @Test
    fun `one-time alarm at the current minute moves to tomorrow`() {
        val next = AlarmSchedule.nextTrigger(at(2026, 12, 21, 7, 30), 7, 30, AlarmSchedule.DAYS_NONE)
        assertEquals(at(2026, 12, 22, 7, 30), next)
    }

    @Test
    fun `weekday alarm on friday evening skips the weekend`() {
        // Friday 25.12.2026 20:00 -> Monday 28.12.
        val next = AlarmSchedule.nextTrigger(at(2026, 12, 25, 20, 0), 7, 0, AlarmSchedule.DAYS_WEEKDAYS)
        assertEquals(at(2026, 12, 28, 7, 0), next)
        assertEquals(DayOfWeek.MONDAY, next.dayOfWeek)
    }

    @Test
    fun `single sunday alarm`() {
        val sunday = AlarmSchedule.dayBit(DayOfWeek.SUNDAY)
        val next = AlarmSchedule.nextTrigger(at(2026, 12, 21, 9, 0), 9, 0, sunday)
        assertEquals(at(2026, 12, 27, 9, 0), next)
    }

    @Test
    fun `daylight saving gap shifts by the gap length`() {
        // 29.03.2026: 02:00-03:00 does not exist in Berlin.
        val next = AlarmSchedule.nextTrigger(at(2026, 3, 29, 1, 0), 2, 30, AlarmSchedule.DAYS_ALL)
        assertEquals(3, next.hour)
        assertEquals(30, next.minute)
        assertEquals(29, next.dayOfMonth)
    }
}
