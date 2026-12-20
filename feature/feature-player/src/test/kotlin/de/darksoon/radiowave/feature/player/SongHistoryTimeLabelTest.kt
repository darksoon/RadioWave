// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.player

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SongHistoryTimeLabelTest {

    private val zone = ZoneId.of("Europe/Berlin")
    private val today = LocalDate.of(2026, 12, 20)

    private fun millis(day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun `today shows only the time`() {
        assertEquals("14:05", songHistoryTimeLabel(millis(20, 14, 5), today, zone, Locale.GERMANY))
    }

    @Test
    fun `english locale uses its own time format`() {
        val label = songHistoryTimeLabel(millis(20, 14, 5), today, zone, Locale.US)
        assertTrue(label, label.startsWith("2:05"))
        assertTrue(label, label.contains("PM"))
    }

    @Test
    fun `older entries show date and time`() {
        val label = songHistoryTimeLabel(millis(19, 23, 59), today, zone, Locale.GERMANY)
        assertTrue(label, label.contains("19.12."))
        assertTrue(label, label.contains("23:59"))
    }

    @Test
    fun `day boundary follows the given time zone`() {
        // 23:30 UTC on the 19th is already 00:30 on the 20th in Berlin.
        val utcLate = ZonedDateTime.of(2026, 12, 19, 23, 30, 0, 0, ZoneId.of("UTC")).toInstant().toEpochMilli()
        assertEquals("00:30", songHistoryTimeLabel(utcLate, today, zone, Locale.GERMANY))
    }
}
