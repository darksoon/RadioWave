// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** Calendar periods of the listening statistics. */
enum class ListeningPeriod {
    WEEK,
    MONTH,
    YEAR,
    ALL,
    ;

    /** First to last day (epoch days, inclusive) of the period [today] is in. */
    fun dayRange(today: LocalDate, firstDayOfWeek: DayOfWeek): LongRange {
        val start = when (this) {
            WEEK -> today.with(TemporalAdjusters.previousOrSame(firstDayOfWeek))
            MONTH -> today.withDayOfMonth(1)
            YEAR -> today.withDayOfYear(1)
            ALL -> return Long.MIN_VALUE..Long.MAX_VALUE
        }
        val end = when (this) {
            WEEK -> start.plusWeeks(1)
            MONTH -> start.plusMonths(1)
            else -> start.plusYears(1)
        }
        return start.toEpochDay() until end.toEpochDay()
    }
}

/** What the statistics page shows for one [ListeningPeriod]. */
data class ListeningStats(
    val totalMs: Long = 0L,
    /** Listening time per weekday; every [DayOfWeek] is present. */
    val weekdayMs: Map<DayOfWeek, Long> = DayOfWeek.entries.associateWith { 0L },
    val stations: List<StationTime> = emptyList(),
    val songs: List<SongPlays> = emptyList(),
    val artists: List<ArtistPlays> = emptyList(),
) {
    data class StationTime(val stationUuid: String, val name: String, val listenedMs: Long)
    data class SongPlays(val artist: String, val title: String, val plays: Int)
    data class ArtistPlays(val artist: String, val plays: Int)
}

/** Listening time and song plays not saved yet, already split by local calendar day. */
data class ListeningBatch(
    val times: List<StationDay>,
    val songs: List<SongDay>,
) {
    val isEmpty: Boolean get() = times.isEmpty() && songs.isEmpty()

    data class StationDay(val day: Long, val stationUuid: String, val stationName: String, val listenedMs: Long)
    data class SongDay(val day: Long, val artist: String, val title: String, val plays: Int)
}

/** Day arithmetic of the listening statistics. Days are [LocalDate.toEpochDay] values. */
object ListeningCalendar {

    /**
     * Splits [durationMs] of listening that ended at [endWallMs] at every local midnight.
     * The duration must come from a monotonic clock, so the sum never depends on wall clock
     * or daylight-saving changes; the wall clock only decides which day gets which share.
     */
    fun splitByDay(endWallMs: Long, durationMs: Long, zone: ZoneId): Map<Long, Long> {
        val shares = LinkedHashMap<Long, Long>()
        var end = endWallMs
        var left = durationMs
        while (left > 0) {
            // The last millisecond listened to: a segment ending exactly at midnight belongs
            // to the day before.
            val day = Instant.ofEpochMilli(end - 1).atZone(zone).toLocalDate()
            val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val share = minOf(left, (end - dayStart).coerceAtLeast(1L))
            shares.merge(day.toEpochDay(), share, Long::plus)
            left -= share
            end -= share
        }
        return shares
    }

    /**
     * Day an old [day] is merged into: the first same weekday of its month. Keeps year, month
     * and weekday, so totals and the weekday chart stay right, with at most seven rows per
     * station and month.
     */
    fun compactedDay(day: Long): Long = day - 7L * ((LocalDate.ofEpochDay(day).dayOfMonth - 1) / 7)
}
