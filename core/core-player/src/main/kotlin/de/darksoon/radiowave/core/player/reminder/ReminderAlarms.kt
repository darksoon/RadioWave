// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import de.darksoon.radiowave.core.player.AlarmScheduler

/**
 * Wakes the app for the next programme reminder. Independent of the radio alarm
 * ([AlarmScheduler]): own request codes and target, and never setAlarmClock, so a reminder does
 * not show up as the device's next alarm.
 *
 * Exact only when the "Alarms & reminders" access is there anyway (the user gave it for the
 * radio alarm); a reminder never needs it. Two alarms cover the same moment, whichever comes
 * first does the work and replaces both:
 *  - the main one: exact, or a ten-minute window without the access;
 *  - a backup that also comes through while the phone is idle, and that stays when the access
 *    is revoked (Android then drops exact alarms without telling the app).
 */
internal object ReminderAlarms {
    private const val LOG_TAG = "RadioWaveReminder"
    const val REQUEST_MAIN = 0x4A20
    const val REQUEST_BACKUP = 0x4A21

    /** Shortest window Android accepts for an inexact alarm. */
    const val WINDOW_MS = 10 * 60_000L

    /** Registers [atMs] in place of whatever was registered; null: nothing to wait for. */
    fun register(context: Context, atMs: Long?) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val main = operation(context, REQUEST_MAIN)
        val backup = operation(context, REQUEST_BACKUP)
        if (atMs == null) {
            alarmManager.cancel(main)
            alarmManager.cancel(backup)
            return
        }
        if (!registerExact(context, alarmManager, atMs, main)) {
            alarmManager.setWindow(AlarmManager.RTC_WAKEUP, atMs, WINDOW_MS, main)
        }
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, backup)
    }

    private fun registerExact(
        context: Context,
        alarmManager: AlarmManager,
        atMs: Long,
        operation: PendingIntent,
    ): Boolean {
        if (!AlarmScheduler.canScheduleExact(context)) return false
        return try {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, operation)
            true
        } catch (e: SecurityException) {
            // Access revoked between the check and the call.
            Log.w(LOG_TAG, "Exact alarm not permitted", e)
            false
        }
    }

    private fun operation(context: Context, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, ProgramReminderReceiver::class.java).setAction(ProgramReminderReceiver.ACTION_DUE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}
