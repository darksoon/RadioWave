// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * Pure scheduling rules for the radio alarm ("Wecker").
 *
 * Days are a bit mask, Monday = bit 0 … Sunday = bit 6. An empty mask means a one-time alarm
 * at the next occurrence of the time.
 */
object AlarmSchedule {
    const val DAYS_NONE = 0
    const val DAYS_WEEKDAYS = 0b0011111
    const val DAYS_ALL = 0b1111111

    /** Snooze lengths offered in the settings; 9 minutes is the classic alarm-clock value. */
    val SNOOZE_MINUTES = listOf(5, 9, 10, 15)
    const val DEFAULT_SNOOZE_MINUTES = 9

    /** Alarm volume (percent of the media volume) choices. */
    val VOLUME_PERCENTS = (10..100 step 10).toList()
    const val DEFAULT_VOLUME_PERCENT = 50

    fun sanitizeSnoozeMinutes(minutes: Int): Int =
        if (minutes in SNOOZE_MINUTES) minutes else DEFAULT_SNOOZE_MINUTES

    fun sanitizeVolumePercent(percent: Int): Int = percent.coerceIn(VOLUME_PERCENTS.first(), 100)

    /**
     * When a snooze of [minutes] started at [nowMs] rings again (epoch millis). Counted from
     * the full minute that started, so "9 min" at 07:00:40 rings at 07:09:00, like the clock
     * shows it.
     */
    fun snoozeTriggerAtMs(nowMs: Long, minutes: Int): Long {
        val minuteStart = nowMs - Math.floorMod(nowMs, 60_000L)
        return minuteStart + sanitizeSnoozeMinutes(minutes) * 60_000L
    }

    fun dayBit(day: DayOfWeek): Int = 1 shl (day.value - 1)

    fun isRepeating(daysMask: Int): Boolean = daysMask and DAYS_ALL != 0

    /**
     * Next moment strictly after [now] at [hour]:[minute] local time on an enabled day.
     * Built from the local date each time, so DST changes keep the wall-clock time. A time in
     * a spring-forward gap is shifted by the gap length (02:30 rings at 03:30 that day).
     */
    fun nextTrigger(now: ZonedDateTime, hour: Int, minute: Int, daysMask: Int): ZonedDateTime {
        val time = LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        var date = now.toLocalDate()
        repeat(8) {
            val candidate = date.atTime(time).atZone(now.zone)
            val dayOk = !isRepeating(daysMask) || daysMask and dayBit(candidate.dayOfWeek) != 0
            if (dayOk && candidate.isAfter(now)) return candidate
            date = date.plusDays(1)
        }
        // Unreachable for a valid mask; keep a sane fallback.
        return date.atTime(time).atZone(now.zone)
    }
}
