// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import de.darksoon.radiowave.core.model.MissedAlarmCheck
import de.darksoon.radiowave.core.model.MissedAlarmReason
import de.darksoon.radiowave.core.model.PlannedAlarm
import java.util.Date

/**
 * Notices a radio alarm that did not ring (process killed by the manufacturer's battery
 * manager, "Alarms & reminders" access revoked, phone off) and tells the user once, with a
 * link to the "Background & alarm" help page in the settings.
 *
 * [AlarmScheduler.update] stores each plan here and checks the previous one before replacing
 * it; the alarm records every ring with [recordFired]. Rules: [MissedAlarmCheck].
 */
object MissedAlarms {
    private const val LOG_TAG = "RadioWaveAlarm"
    private const val PREFS = "alarm_watch"
    private const val KEY_TRIGGER = "plan_trigger"
    private const val KEY_PLANNED_WALL = "plan_wall"
    private const val KEY_PLANNED_ELAPSED = "plan_elapsed"
    private const val KEY_BOOT = "plan_boot"
    private const val KEY_REGISTERED = "plan_registered"
    private const val KEY_FIRED = "last_fired"
    private const val KEY_MISSED_TRIGGER = "missed_trigger"
    private const val KEY_MISSED_REASON = "missed_reason"
    private const val CHANNEL_ID = "radiowave_alarm_missed"
    const val NOTIFICATION_ID = 46

    /**
     * Opens the app on the "Background & alarm" settings page (MainActivity reads the action;
     * the intent targets the launcher activity explicitly).
     */
    const val ACTION_OPEN_RELIABILITY = "de.darksoon.radiowave.action.OPEN_RELIABILITY"

    /** A missed alarm the user has not acknowledged yet. */
    data class Missed(val triggerAtMs: Long, val reason: MissedAlarmReason)

    /**
     * Checks the stored plan; a miss is remembered and notified when [report] is true (alarm
     * still on). Must run before [recordPlan] replaces the plan.
     */
    fun checkPrevious(
        context: Context,
        report: Boolean,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        bootCount: Int = bootCount(context),
    ): MissedAlarmReason? {
        val prefs = prefs(context)
        val plan = loadPlan(context)
        val fired = prefs.getLong(KEY_FIRED, 0L).takeIf { it > 0L }
        val reason = MissedAlarmCheck.evaluate(plan, fired, nowWallMs, nowElapsedMs, bootCount) ?: return null
        // Judged once: the plan is gone even if the caller doesn't plan a new one.
        clearPlan(context)
        if (!report || plan == null) return null
        Log.w(LOG_TAG, "Radio alarm did not ring ($reason)")
        prefs.edit()
            .putLong(KEY_MISSED_TRIGGER, plan.triggerAtMs)
            .putString(KEY_MISSED_REASON, reason.name)
            .apply()
        notify(context, plan.triggerAtMs, reason)
        return reason
    }

    /** Stores the next planned alarm; [registered] false: wanted but not registrable. */
    fun recordPlan(
        context: Context,
        triggerAtMs: Long,
        registered: Boolean,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        bootCount: Int = bootCount(context),
    ) {
        prefs(context).edit()
            .putLong(KEY_TRIGGER, triggerAtMs)
            .putLong(KEY_PLANNED_WALL, nowWallMs)
            .putLong(KEY_PLANNED_ELAPSED, nowElapsedMs)
            .putInt(KEY_BOOT, bootCount)
            .putBoolean(KEY_REGISTERED, registered)
            .apply()
    }

    fun clearPlan(context: Context) {
        prefs(context).edit()
            .remove(KEY_TRIGGER)
            .remove(KEY_PLANNED_WALL)
            .remove(KEY_PLANNED_ELAPSED)
            .remove(KEY_BOOT)
            .remove(KEY_REGISTERED)
            .apply()
    }

    /**
     * The regular alarm fired (whatever it then did: play, tone, skipped for a call). A miss
     * reported for this very alarm moments ago (late delivery that cold-started the app) is
     * withdrawn.
     */
    fun recordFired(context: Context, nowMs: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_FIRED, nowMs).apply()
        val missed = missed(context) ?: return
        if (nowMs >= missed.triggerAtMs - MissedAlarmCheck.EARLY_TOLERANCE_MS &&
            nowMs - missed.triggerAtMs <= WITHDRAW_WINDOW_MS
        ) {
            dismiss(context)
        }
    }

    fun missed(context: Context): Missed? {
        val prefs = prefs(context)
        val trigger = prefs.getLong(KEY_MISSED_TRIGGER, 0L).takeIf { it > 0L } ?: return null
        val reason = prefs.getString(KEY_MISSED_REASON, null)
            ?.let { name -> MissedAlarmReason.entries.firstOrNull { it.name == name } }
            ?: MissedAlarmReason.NOT_FIRED
        return Missed(trigger, reason)
    }

    /** The user saw the hint: remove it and its notification. */
    fun dismiss(context: Context) {
        prefs(context).edit().remove(KEY_MISSED_TRIGGER).remove(KEY_MISSED_REASON).apply()
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    }

    internal fun loadPlan(context: Context): PlannedAlarm? {
        val prefs = prefs(context)
        val trigger = prefs.getLong(KEY_TRIGGER, 0L).takeIf { it > 0L } ?: return null
        return PlannedAlarm(
            triggerAtMs = trigger,
            plannedAtWallMs = prefs.getLong(KEY_PLANNED_WALL, 0L),
            plannedAtElapsedMs = prefs.getLong(KEY_PLANNED_ELAPSED, 0L),
            bootCount = prefs.getInt(KEY_BOOT, -1),
            registered = prefs.getBoolean(KEY_REGISTERED, true),
        )
    }

    /** Opens the app on the "Background & alarm" page. */
    fun reliabilityIntent(context: Context): Intent? =
        context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.setAction(ACTION_OPEN_RELIABILITY)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    private fun notify(context: Context, triggerAtMs: Long, reason: MissedAlarmReason) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            // The hint in the alarm settings remains.
            return
        }
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(context.getString(R.string.alarm_missed_channel_name))
                .build(),
        )
        val time = DateFormat.getTimeFormat(context).format(Date(triggerAtMs))
        val reasonText = context.getString(textFor(reason), time)
        val text = if (reason == MissedAlarmReason.DEVICE_OFF) {
            reasonText
        } else {
            reasonText + " " + context.getString(R.string.alarm_missed_tap)
        }
        val tap = reliabilityIntent(context)?.let {
            PendingIntent.getActivity(
                context,
                NOTIFICATION_ID,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon)
            .setContentTitle(context.getString(R.string.alarm_missed_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(tap)
            .build()
        try {
            manager.notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            Log.w(LOG_TAG, "Could not show the missed-alarm notification", e)
        }
    }

    fun textFor(reason: MissedAlarmReason): Int = when (reason) {
        MissedAlarmReason.NOT_FIRED -> R.string.alarm_missed_not_fired
        MissedAlarmReason.NOT_ALLOWED -> R.string.alarm_missed_not_allowed
        MissedAlarmReason.DEVICE_OFF -> R.string.alarm_missed_device_off
    }

    private fun bootCount(context: Context): Int =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }
            .getOrDefault(-1)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** A miss notified up to this long after the alarm time is withdrawn when it still rings. */
    private const val WITHDRAW_WINDOW_MS = 60 * 60_000L
}
