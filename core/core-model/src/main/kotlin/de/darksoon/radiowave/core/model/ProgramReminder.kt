// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlinx.serialization.Serializable

/**
 * "Remind me of this programme": a plain notification at [hour]:[minute] on [days]
 * ([AlarmSchedule] mask; empty = once). Carries its own copy of the station, so
 * it also works for stations that are not favourites (any more).
 */
@Serializable
data class ProgramReminder(
    val id: String,
    /** Name of the programme; blank: only the station name is shown. */
    val title: String = "",
    val hour: Int,
    val minute: Int,
    val days: Int = AlarmSchedule.DAYS_NONE,
    /** ISO local date [plannedAtMs] was planned for. */
    val plannedDate: String? = null,
    val enabled: Boolean = true,
    /** The moment last planned (epoch millis); still set in the past = not delivered yet. */
    val plannedAtMs: Long? = null,
    /** When a one-time reminder should have come but could not be shown; until used again. */
    val missedAtMs: Long? = null,
    val stationUuid: String,
    val stationName: String,
    val streamUrl: String,
    val faviconUrl: String? = null,
    val homepageUrl: String? = null,
    val country: String? = null,
    val countryCode: String? = null,
) {
    val isRepeating: Boolean get() = AlarmSchedule.isRepeating(days)

    fun toStation(): Station = Station(
        uuid = stationUuid,
        name = stationName,
        streamUrl = streamUrl,
        homepageUrl = homepageUrl,
        faviconUrl = faviconUrl,
        country = country,
        countryCode = countryCode,
    )

    fun withStation(station: Station): ProgramReminder = copy(
        stationUuid = station.uuid,
        stationName = station.name,
        streamUrl = station.streamUrl,
        homepageUrl = station.homepageUrl,
        faviconUrl = station.faviconUrl,
        country = station.country,
        countryCode = station.countryCode,
    )
}

/** Pure planning rules for [ProgramReminder]s; wall-clock rules as in [AlarmSchedule]. */
object ProgramReminderPlanner {
    /**
     * A reminder delivered up to this late (inexact alarm, phone was off) is still shown;
     * later the programme is most likely over.
     */
    const val LATE_WINDOW_MS = 90 * 60_000L

    data class Plan(
        /** All reminders with their next moment; finished one-time reminders are off. */
        val reminders: List<ProgramReminder>,
        /** To be shown now, as they were planned. */
        val due: List<ProgramReminder>,
        /** Next moment of any reminder (epoch millis). */
        val nextAtMs: Long?,
    )

    /** Fresh plan for a new, edited or re-enabled reminder: the next occurrence after [now]. */
    fun arm(reminder: ProgramReminder, now: ZonedDateTime): ProgramReminder {
        val next = AlarmSchedule.nextTrigger(now, reminder.hour, reminder.minute, reminder.days)
        return reminder.copy(
            enabled = true,
            plannedDate = next.toLocalDate().toString(),
            plannedAtMs = next.toInstant().toEpochMilli(),
            missedAtMs = null,
        )
    }

    fun disarm(reminder: ProgramReminder): ProgramReminder =
        reminder.copy(enabled = false, plannedDate = null, plannedAtMs = null, missedAtMs = null)

    /** Off after a moment the user heard nothing of; the overview says so. */
    fun missed(reminder: ProgramReminder, plannedAtMs: Long?): ProgramReminder =
        disarm(reminder).copy(missedAtMs = plannedAtMs)

    /**
     * Run whenever an alarm fires, the app starts, the phone booted or the clock or time zone
     * changed: hands out what is due and plans everything else for the current clock.
     * Running it again right away changes nothing, so nothing is shown twice.
     */
    fun evaluate(reminders: List<ProgramReminder>, now: ZonedDateTime): Plan {
        val nowMs = now.toInstant().toEpochMilli()
        val due = mutableListOf<ProgramReminder>()
        val planned = reminders.map { reminder ->
            if (!reminder.enabled) return@map reminder
            val plannedAt = reminder.plannedAtMs
            if (plannedAt != null && plannedAt <= nowMs) {
                val inTime = nowMs - plannedAt <= LATE_WINDOW_MS
                if (inTime) due += reminder
                when {
                    reminder.isRepeating -> arm(reminder, now)
                    inTime -> disarm(reminder)
                    else -> missed(reminder, plannedAt)
                }
            } else {
                replan(reminder, now, nowMs)
            }
        }
        return Plan(
            reminders = planned,
            due = due,
            nextAtMs = planned.filter { it.enabled }.mapNotNull { it.plannedAtMs }.minOrNull(),
        )
    }

    /**
     * A moment still ahead, looked at with the current clock and time zone. The wall-clock time
     * counts. Only when travelling east skipped it (planned for 20:00, it is suddenly 20:30)
     * the original moment stays, so the reminder comes instead of being lost.
     */
    private fun replan(reminder: ProgramReminder, now: ZonedDateTime, nowMs: Long): ProgramReminder {
        val date = reminder.plannedDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (reminder.plannedAtMs == null || date == null) return arm(reminder, now)
        val time = LocalTime.of(reminder.hour.coerceIn(0, 23), reminder.minute.coerceIn(0, 59))
        val at = date.atTime(time).atZone(now.zone).toInstant().toEpochMilli()
        return when {
            at <= nowMs -> reminder
            reminder.isRepeating -> arm(reminder, now)
            else -> reminder.copy(plannedAtMs = at)
        }
    }
}
