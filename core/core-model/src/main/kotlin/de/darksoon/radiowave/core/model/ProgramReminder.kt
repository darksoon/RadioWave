// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import kotlinx.serialization.Serializable

/**
 * "Remind me of this programme": a plain notification at [hour]:[minute] on [days]
 * ([AlarmSchedule] mask; empty = once on [onceDate]). Carries its own copy of the station, so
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
    /** ISO date of a one-time reminder. */
    val onceDate: String? = null,
    val enabled: Boolean = true,
    /** The moment last planned (epoch millis); still set in the past = not delivered yet. */
    val plannedAtMs: Long? = null,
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
            onceDate = if (reminder.isRepeating) null else next.toLocalDate().toString(),
            plannedAtMs = next.toInstant().toEpochMilli(),
        )
    }

    fun disarm(reminder: ProgramReminder): ProgramReminder =
        reminder.copy(enabled = false, onceDate = null, plannedAtMs = null)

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
                if (nowMs - plannedAt <= LATE_WINDOW_MS) due += reminder
                if (reminder.isRepeating) arm(reminder, now) else disarm(reminder)
            } else if (reminder.isRepeating) {
                arm(reminder, now)
            } else {
                planOnce(reminder, now, nowMs)
            }
        }
        return Plan(
            reminders = planned,
            due = due,
            nextAtMs = planned.filter { it.enabled }.mapNotNull { it.plannedAtMs }.minOrNull(),
        )
    }

    /** A one-time reminder keeps its date and wall-clock time, also in another time zone. */
    private fun planOnce(reminder: ProgramReminder, now: ZonedDateTime, nowMs: Long): ProgramReminder {
        val date = reminder.onceDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: return arm(reminder, now)
        val time = LocalTime.of(reminder.hour.coerceIn(0, 23), reminder.minute.coerceIn(0, 59))
        val at = date.atTime(time).atZone(now.zone).toInstant().toEpochMilli()
        return when {
            at > nowMs -> reminder.copy(plannedAtMs = at)
            // Skipped by travelling east: keep the original moment instead of losing it.
            reminder.plannedAtMs != null -> reminder
            else -> disarm(reminder)
        }
    }
}
