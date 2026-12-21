// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationManagerCompat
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
    internal const val REQUEST_CODE = 0x4A1A

    /** Snooze: its own PendingIntent, so it never replaces or cancels the regular alarm. */
    internal const val SNOOZE_REQUEST_CODE = 0x4A1C
    private const val SNOOZE_PREFS = "alarm_snooze"

    /**
     * "Snoozing until …" notification (posted by the alarm service in the auto module). Its own
     * ID, apart from the alarm notification 43, so removing one never races with the other.
     */
    const val SNOOZE_NOTIFICATION_ID = 45
    private const val KEY_SNOOZE_AT = "trigger_at"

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
     * Full-screen alarm on the lock screen (USE_FULL_SCREEN_INTENT). Granted below Android 14;
     * from 14 on Play grants it only to some apps and the user can switch it on or off.
     */
    fun canUseFullScreenIntent(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        return context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() == true
    }

    /** System page to allow full-screen alarms (Android 14+), or null. */
    fun fullScreenIntentSettingsIntent(context: Context): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        return Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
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
        // Did the alarm planned last time ring? Judged before that plan is replaced.
        MissedAlarms.checkPrevious(context, report = settings.alarmEnabled)
        if (!settings.alarmEnabled) {
            alarmManager.cancel(operation)
            MissedAlarms.clearPlan(context)
            return null
        }
        val triggerAt = AlarmSchedule
            .nextTrigger(now, settings.alarmHour, settings.alarmMinute, settings.alarmDays)
            .toInstant()
            .toEpochMilli()
        if (!canScheduleExact(context)) {
            alarmManager.cancel(operation)
            // Still remembered: if the access stays off, the user hears about the silent alarm.
            MissedAlarms.recordPlan(context, triggerAt, registered = false)
            return null
        }
        return try {
            alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showIntent(context)), operation)
            MissedAlarms.recordPlan(context, triggerAt, registered = true)
            triggerAt
        } catch (e: SecurityException) {
            // Access revoked between the check and the call.
            Log.w(LOG_TAG, "Exact alarm not permitted", e)
            MissedAlarms.recordPlan(context, triggerAt, registered = false)
            null
        }
    }

    /**
     * Rings the alarm again [minutes] after now (see [AlarmSchedule.snoozeTriggerAtMs]), as a
     * one-time alarm next to the regular one, which stays as it is. Returns the trigger time
     * in epoch millis, or null when exact alarms aren't allowed.
     */
    fun snooze(context: Context, minutes: Int, nowMs: Long = System.currentTimeMillis()): Long? {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return null
        if (!canScheduleExact(context)) return null
        val triggerAt = AlarmSchedule.snoozeTriggerAtMs(nowMs, minutes)
        return if (registerSnooze(context, alarmManager, triggerAt)) {
            snoozePrefs(context).edit().putLong(KEY_SNOOZE_AT, triggerAt).apply()
            triggerAt
        } else {
            null
        }
    }

    /**
     * Ends a pending snooze for good (its "Off", the alarm switched off in the settings, or
     * expired while the phone was off): no alarm, no notification, media volume back.
     */
    fun cancelSnooze(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(snoozeOperation(context))
        consumeSnooze(context)
        AlarmVolumeStore.restore(context)
        AlarmSpeakerRoute.release()
    }

    /**
     * The snooze rings now: forget its time and notification. The volume record stays, the
     * ringing alarm sets the volume again and its "Off" restores it.
     */
    fun consumeSnooze(context: Context) {
        snoozePrefs(context).edit().remove(KEY_SNOOZE_AT).apply()
        NotificationManagerCompat.from(context).cancel(SNOOZE_NOTIFICATION_ID)
    }

    /** Trigger time of the pending snooze in epoch millis, or null. */
    fun snoozedUntil(context: Context): Long? =
        snoozePrefs(context).getLong(KEY_SNOOZE_AT, 0L).takeIf { it > 0L }

    /**
     * AlarmManager forgets alarms on reboot: registers a still pending snooze again. A snooze
     * whose time passed while the phone was off is dropped (it would ring late, out of the blue).
     */
    fun restoreSnooze(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val triggerAt = snoozedUntil(context) ?: return
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        if (triggerAt <= nowMs || !canScheduleExact(context) || !registerSnooze(context, alarmManager, triggerAt)) {
            cancelSnooze(context)
        }
    }

    private fun registerSnooze(context: Context, alarmManager: AlarmManager, triggerAt: Long): Boolean = try {
        alarmManager.setAlarmClock(
            AlarmManager.AlarmClockInfo(triggerAt, showIntent(context, SNOOZE_REQUEST_CODE)),
            snoozeOperation(context),
        )
        true
    } catch (e: SecurityException) {
        Log.w(LOG_TAG, "Exact alarm not permitted (snooze)", e)
        false
    }

    private fun snoozePrefs(context: Context) =
        context.applicationContext.getSharedPreferences(SNOOZE_PREFS, Context.MODE_PRIVATE)

    private fun operation(context: Context): PendingIntent =
        PendingIntent.getForegroundService(
            context,
            REQUEST_CODE,
            PlaybackServiceIntents.alarm(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    internal fun snoozeOperation(context: Context): PendingIntent =
        PendingIntent.getForegroundService(
            context,
            SNOOZE_REQUEST_CODE,
            PlaybackServiceIntents.alarm(context, snooze = true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /** Tapping the alarm in the system UI (status bar / clock) opens the app. */
    private fun showIntent(context: Context, requestCode: Int = REQUEST_CODE): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        return PendingIntent.getActivity(
            context,
            requestCode,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
