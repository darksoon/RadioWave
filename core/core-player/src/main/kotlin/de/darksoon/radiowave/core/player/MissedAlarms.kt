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
import androidx.annotation.VisibleForTesting
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import de.darksoon.radiowave.core.model.MissedAlarmCheck
import de.darksoon.radiowave.core.model.MissedAlarmReason
import de.darksoon.radiowave.core.model.PlannedAlarm
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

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
    // Key prefixes: the current plan, and a due plan kept for a later verdict.
    internal const val PLAN = "plan_"
    internal const val PENDING = "pending_"
    private const val KEY_TRIGGER = "trigger"
    private const val KEY_PLANNED_WALL = "wall"
    private const val KEY_PLANNED_ELAPSED = "elapsed"
    private const val KEY_BOOT = "boot"
    private const val KEY_REGISTERED = "registered"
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
     * Checks the stored plan (and one kept as pending earlier); a miss is remembered and
     * notified when [report] is true (alarm still on). Must run before [recordPlan] replaces
     * the plan. A plan that is due but still inside the grace period is kept as pending and
     * judged at a later check or ring, so a quick app start right after a silent alarm doesn't
     * lose it.
     */
    fun checkPrevious(
        context: Context,
        report: Boolean,
        nowWallMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        bootCount: Int = bootCount(context),
    ): MissedAlarmReason? {
        val fired = lastFired(context)
        var reported = judgePending(context, report, fired, nowWallMs, nowElapsedMs, bootCount)
        val plan = loadPlan(context, PLAN) ?: return reported
        val reason = MissedAlarmCheck.evaluate(plan, fired, nowWallMs, nowElapsedMs, bootCount)
        when {
            reason != null -> {
                // Judged once: the plan is gone even if the caller doesn't plan a new one.
                clearPlan(context)
                if (report) reported = report(context, plan, reason)
            }
            MissedAlarmCheck.isPending(plan, fired, nowWallMs, nowElapsedMs, bootCount) -> {
                savePlan(context, PENDING, plan)
                clearPlan(context)
            }
        }
        return reported
    }

    private fun judgePending(
        context: Context,
        report: Boolean,
        fired: Long?,
        nowWallMs: Long,
        nowElapsedMs: Long,
        bootCount: Int,
    ): MissedAlarmReason? {
        val pending = loadPlan(context, PENDING) ?: return null
        val reason = MissedAlarmCheck.evaluate(pending, fired, nowWallMs, nowElapsedMs, bootCount)
        if (reason == null && MissedAlarmCheck.isPending(pending, fired, nowWallMs, nowElapsedMs, bootCount)) {
            return null
        }
        removePlan(context, PENDING)
        return if (reason != null && report) report(context, pending, reason) else null
    }

    private fun report(context: Context, plan: PlannedAlarm, reason: MissedAlarmReason): MissedAlarmReason {
        Log.w(LOG_TAG, "Radio alarm did not ring ($reason)")
        prefs(context).edit()
            .putLong(KEY_MISSED_TRIGGER, plan.triggerAtMs)
            .putString(KEY_MISSED_REASON, reason.name)
            .apply()
        // Channel and notification off the calling (possibly main) thread.
        val appContext = context.applicationContext
        if (notifyInline) {
            notify(appContext, plan.triggerAtMs, reason)
        } else {
            notifyScope.launch { notify(appContext, plan.triggerAtMs, reason) }
        }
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
        savePlan(context, PLAN, PlannedAlarm(triggerAtMs, nowWallMs, nowElapsedMs, bootCount, registered))
    }

    fun clearPlan(context: Context) = removePlan(context, PLAN)

    /**
     * An alarm is planned (switched on). Cleared when the alarm is switched off, so a stale
     * alarm-clock broadcast of a disabled alarm can be told apart without reading the settings.
     */
    fun isPlanned(context: Context): Boolean = loadPlan(context) != null

    private fun savePlan(context: Context, prefix: String, plan: PlannedAlarm) {
        prefs(context).edit()
            .putLong(prefix + KEY_TRIGGER, plan.triggerAtMs)
            .putLong(prefix + KEY_PLANNED_WALL, plan.plannedAtWallMs)
            .putLong(prefix + KEY_PLANNED_ELAPSED, plan.plannedAtElapsedMs)
            .putInt(prefix + KEY_BOOT, plan.bootCount)
            .putBoolean(prefix + KEY_REGISTERED, plan.registered)
            .apply()
    }

    private fun removePlan(context: Context, prefix: String) {
        prefs(context).edit()
            .remove(prefix + KEY_TRIGGER)
            .remove(prefix + KEY_PLANNED_WALL)
            .remove(prefix + KEY_PLANNED_ELAPSED)
            .remove(prefix + KEY_BOOT)
            .remove(prefix + KEY_REGISTERED)
            .apply()
    }

    /**
     * The regular alarm fired (whatever it then did: play, tone, skipped for a call). A miss
     * reported for this very alarm moments ago (late delivery that cold-started the app) is
     * withdrawn.
     */
    fun recordFired(
        context: Context,
        nowMs: Long = System.currentTimeMillis(),
        nowElapsedMs: Long = SystemClock.elapsedRealtime(),
        bootCount: Int = bootCount(context),
    ) {
        prefs(context).edit().putLong(KEY_FIRED, nowMs).apply()
        // A plan kept as pending: this ring either is that alarm (late) or shows it was missed.
        judgePending(context, report = true, nowMs, nowMs, nowElapsedMs, bootCount)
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

    internal fun loadPlan(context: Context, prefix: String = PLAN): PlannedAlarm? {
        val prefs = prefs(context)
        val trigger = prefs.getLong(prefix + KEY_TRIGGER, 0L).takeIf { it > 0L } ?: return null
        return PlannedAlarm(
            triggerAtMs = trigger,
            plannedAtWallMs = prefs.getLong(prefix + KEY_PLANNED_WALL, 0L),
            plannedAtElapsedMs = prefs.getLong(prefix + KEY_PLANNED_ELAPSED, 0L),
            bootCount = prefs.getInt(prefix + KEY_BOOT, -1),
            registered = prefs.getBoolean(prefix + KEY_REGISTERED, true),
        )
    }

    private fun lastFired(context: Context): Long? =
        prefs(context).getLong(KEY_FIRED, 0L).takeIf { it > 0L }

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
        val text = if (reason == MissedAlarmReason.DEVICE_OFF || reason == MissedAlarmReason.REBOOTED) {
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
        MissedAlarmReason.REBOOTED -> R.string.alarm_missed_rebooted
    }

    private fun bootCount(context: Context): Int =
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }
            .getOrDefault(-1)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val notifyScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Tests: post the notification on the calling thread. */
    @VisibleForTesting
    internal var notifyInline = false

    /** A miss notified up to this long after the alarm time is withdrawn when it still rings. */
    private const val WITHDRAW_WINDOW_MS = 60 * 60_000L
}
