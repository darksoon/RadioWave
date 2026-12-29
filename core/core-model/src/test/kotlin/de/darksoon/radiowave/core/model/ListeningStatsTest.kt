// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

class ListeningStatsTest {

    private val berlin = ZoneId.of("Europe/Berlin")

    private fun millis(zone: ZoneId, y: Int, m: Int, d: Int, h: Int, min: Int) =
        LocalDateTime.of(y, m, d, h, min).atZone(zone).toInstant().toEpochMilli()

    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).toEpochDay()

    private fun minutes(value: Long) = TimeUnit.MINUTES.toMillis(value)

    @Test
    fun `time within one day stays on that day`() {
        val end = millis(berlin, 2026, 12, 24, 14, 0)
        assertEquals(mapOf(day(2026, 12, 24) to minutes(30)), ListeningCalendar.splitByDay(end, minutes(30), berlin))
    }

    @Test
    fun `time across midnight is split`() {
        val end = millis(berlin, 2026, 12, 25, 0, 20)
        assertEquals(
            mapOf(day(2026, 12, 25) to minutes(20), day(2026, 12, 24) to minutes(10)),
            ListeningCalendar.splitByDay(end, minutes(30), berlin),
        )
    }

    @Test
    fun `time ending exactly at midnight belongs to the day before`() {
        val end = millis(berlin, 2026, 12, 25, 0, 0)
        assertEquals(mapOf(day(2026, 12, 24) to minutes(5)), ListeningCalendar.splitByDay(end, minutes(5), berlin))
    }

    @Test
    fun `days of 23 and 25 hours keep the real duration`() {
        // Spring forward: 29 March 2026 has 23 hours.
        assertEquals(
            mapOf(
                day(2026, 3, 30) to minutes(60),
                day(2026, 3, 29) to minutes(23 * 60),
                day(2026, 3, 28) to minutes(60),
            ),
            ListeningCalendar.splitByDay(millis(berlin, 2026, 3, 30, 1, 0), minutes(25 * 60), berlin),
        )
        // Fall back: 25 October 2026 has 25 hours.
        assertEquals(
            mapOf(day(2026, 10, 26) to minutes(60), day(2026, 10, 25) to minutes(25 * 60)),
            ListeningCalendar.splitByDay(millis(berlin, 2026, 10, 26, 1, 0), minutes(26 * 60), berlin),
        )
    }

    @Test
    fun `day depends on the time zone`() {
        val end = millis(berlin, 2026, 12, 25, 3, 0)
        val newYork = ZoneId.of("America/New_York")
        assertEquals(setOf(day(2026, 12, 24)), ListeningCalendar.splitByDay(end, minutes(5), newYork).keys)
    }

    @Test
    fun `no duration gives no share`() {
        assertTrue(ListeningCalendar.splitByDay(0L, 0L, berlin).isEmpty())
        assertTrue(ListeningCalendar.splitByDay(0L, -5L, berlin).isEmpty())
    }

    @Test
    fun `compacted day keeps month and weekday`() {
        for (offset in 0L until 800L) {
            val date = LocalDate.of(2023, 1, 1).plusDays(offset)
            val target = LocalDate.ofEpochDay(ListeningCalendar.compactedDay(date.toEpochDay()))
            assertEquals(date.withDayOfMonth(1), target.withDayOfMonth(1))
            assertEquals(date.dayOfWeek, target.dayOfWeek)
            assertTrue(target.dayOfMonth in 1..7)
            assertEquals(target.toEpochDay(), ListeningCalendar.compactedDay(target.toEpochDay()))
        }
    }

    @Test
    fun `periods are calendar periods`() {
        val today = LocalDate.of(2026, 12, 24) // Thursday
        assertEquals(
            day(2026, 12, 21)..day(2026, 12, 27),
            ListeningPeriod.WEEK.dayRange(today, DayOfWeek.MONDAY),
        )
        assertEquals(
            day(2026, 12, 20)..day(2026, 12, 26),
            ListeningPeriod.WEEK.dayRange(today, DayOfWeek.SUNDAY),
        )
        assertEquals(day(2026, 12, 1)..day(2026, 12, 31), ListeningPeriod.MONTH.dayRange(today, DayOfWeek.MONDAY))
        assertEquals(day(2026, 1, 1)..day(2026, 12, 31), ListeningPeriod.YEAR.dayRange(today, DayOfWeek.MONDAY))
        assertTrue(0L in ListeningPeriod.ALL.dayRange(today, DayOfWeek.MONDAY))
    }

    @Test
    fun `week reaches over the end of the year`() {
        assertEquals(
            day(2026, 12, 28)..day(2027, 1, 3),
            ListeningPeriod.WEEK.dayRange(LocalDate.of(2027, 1, 1), DayOfWeek.MONDAY),
        )
    }
}
