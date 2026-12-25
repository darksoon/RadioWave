// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.reminders

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import de.darksoon.radiowave.core.model.AlarmSchedule
import de.darksoon.radiowave.core.model.ProgramReminder
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** "Fri · 8:00 PM", "Every day · …", for a one-time reminder its date, or only the time when it is over. */
@Composable
internal fun reminderWhenText(reminder: ProgramReminder): String {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val plannedAt = reminder.plannedAtMs
    if (!reminder.isRepeating) {
        val missedAt = reminder.missedAtMs
        if (missedAt != null) return stringResource(R.string.reminders_missed, momentText(context, missedAt, locale))
        return if (plannedAt != null) {
            momentText(context, plannedAt, locale)
        } else {
            stringResource(R.string.reminders_when, stringResource(R.string.reminders_once), timeText(context, reminder.hour, reminder.minute, locale))
        }
    }
    val days = if (reminder.days and AlarmSchedule.DAYS_ALL == AlarmSchedule.DAYS_ALL) {
        stringResource(R.string.reminders_daily)
    } else {
        dayNames(reminder.days, locale)
    }
    return stringResource(R.string.reminders_when, days, timeText(context, reminder.hour, reminder.minute, locale))
}

internal fun dayNames(daysMask: Int, locale: Locale): String =
    DayOfWeek.entries
        .filter { daysMask and AlarmSchedule.dayBit(it) != 0 }
        .joinToString(", ") { it.getDisplayName(TextStyle.SHORT, locale) }

/** Weekday, date and time in the user's format. */
internal fun momentText(context: Context, atMs: Long, locale: Locale): String {
    val pattern = DateFormat.getBestDateTimePattern(
        locale,
        if (DateFormat.is24HourFormat(context)) "EEEddMMMHHmm" else "EEEdMMMhmma",
    )
    return DateFormat.format(pattern, Date(atMs)).toString()
}

private fun timeText(context: Context, hour: Int, minute: Int, locale: Locale): String {
    val pattern = DateFormat.getBestDateTimePattern(
        locale,
        if (DateFormat.is24HourFormat(context)) "HHmm" else "hmma",
    )
    val time = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
    }
    return DateFormat.format(pattern, time).toString()
}
