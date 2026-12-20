// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.model.AlarmSchedule
import java.time.ZonedDateTime

/**
 * Keeps the single radio alarm registered with [AlarmManager.setAlarmClock].
 *
 * setAlarmClock (not setExact) because it is shown as the device's next alarm, survives Doze
 * and may start a foreground service from the background. The operation is a
 * foreground-service PendingIntent straight to the playback service, like a widget tap.
 * Since Android 12 it needs the "Alarms & reminders" special access
 * (SCHEDULE_EXACT_ALARM); without it nothing is registered and the UI asks for it.
 */
object AlarmScheduler {
    private const val LOG_TAG = "RadioWaveAlarm"
    private const val REQUEST_CODE = 0x4A1A

    fun canScheduleExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
    }

    /** Settings screen for the "Alarms & reminders" access of this app (Android 12+). */
    fun exactAlarmSettingsIntent(context: Context): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
            .setData(android.net.Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Registers the next alarm for [settings], or cancels it when the alarm is off or exact
     * alarms are not allowed. Returns the trigger time in epoch millis, or null.
     */
    fun update(
        context: Context,
        settings: AppSettingsState,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): Long? {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return null
        val operation = operation(context)
        if (!settings.alarmEnabled || !canScheduleExact(context)) {
            alarmManager.cancel(operation)
            return null
        }
        val triggerAt = AlarmSchedule
            .nextTrigger(now, settings.alarmHour, settings.alarmMinute, settings.alarmDays)
            .toInstant()
            .toEpochMilli()
        return try {
            alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showIntent(context)), operation)
            triggerAt
        } catch (e: SecurityException) {
            // Access revoked between the check and the call.
            Log.w(LOG_TAG, "Exact alarm not permitted", e)
            null
        }
    }

    private fun operation(context: Context): PendingIntent =
        PendingIntent.getForegroundService(
            context,
            REQUEST_CODE,
            PlaybackServiceIntents.alarm(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** Tapping the alarm in the system UI (status bar / clock) opens the app. */
    private fun showIntent(context: Context): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        return PendingIntent.getActivity(
            context,
            REQUEST_CODE,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
