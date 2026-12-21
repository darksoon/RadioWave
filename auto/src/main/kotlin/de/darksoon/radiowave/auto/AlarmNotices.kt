// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.DateFormat
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import de.darksoon.radiowave.core.player.AlarmScheduler
import java.util.Date

/**
 * The radio alarm's notifications outside the foreground service: "Snooze / Off" while the
 * station plays (ID 43, plain notification) and "Snoozing until …" (ID 45). Also remembers
 * whether the playing notification is up, so its buttons, the swipe and the watcher in
 * [RadioAlarmRequests] act only once.
 */
internal object AlarmNotices {
    const val ALARM_NOTIFICATION_ID = 43
    private const val LOG_TAG = "RadioWaveAlarm"
    private const val CHANNEL_ID = "radiowave_alarm"
    private const val PREFS = "alarm_notices"
    private const val KEY_PLAYING = "playing"
    private const val KEY_SNOOZE_MINUTES = "snooze_minutes"

    /** How long "Snooze / Off" stays while the station plays. */
    const val PLAYING_NOTICE_MS = 10 * 60_000L

    fun builder(context: Context): NotificationCompat.Builder {
        NotificationManagerCompat.from(context).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName(context.getString(R.string.alarm_channel_name))
                .setSound(null, null)
                .build(),
        )
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon)
            .setContentTitle(context.getString(R.string.alarm_notification_title))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOnlyAlertOnce(true)
    }

    /**
     * The station plays: "Snooze / Off" as a plain notification (no foreground service needed
     * for it). Swiping it away ends the alarm but keeps the radio playing. Returns false when
     * it could not be shown (notifications off).
     */
    fun showPlaying(context: Context, stationName: String?, snoozeMinutes: Int): Boolean {
        markPlaying(context, snoozeMinutes)
        return post(context, ALARM_NOTIFICATION_ID, playingNotification(context, stationName, snoozeMinutes))
    }

    /** The playing phase starts: its buttons (receiver) act from now on. */
    fun markPlaying(context: Context, snoozeMinutes: Int) {
        prefs(context).edit()
            .putBoolean(KEY_PLAYING, true)
            .putInt(KEY_SNOOZE_MINUTES, snoozeMinutes)
            .apply()
    }

    /**
     * "Snooze / Off" while the station plays; posted plainly ([showPlaying]) or as the tone
     * service's foreground notification during its watch.
     */
    fun playingNotification(
        context: Context,
        stationName: String?,
        snoozeMinutes: Int,
        fullScreen: Boolean = false,
    ): Notification {
        val text = stationName?.takeIf { it.isNotBlank() }
            ?.let { context.getString(R.string.alarm_notification_playing, it) }
            ?: context.getString(R.string.alarm_notification_playing_generic)
        val notification = builder(context)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(false)
            // Backstop; the watcher in RadioAlarmRequests normally ends it first.
            .setTimeoutAfter(PLAYING_NOTICE_MS + 60_000L)
            .setDeleteIntent(receiverIntent(context, AlarmActionReceiver.ACTION_PLAYING_DISMISS))
            // Tap: the full-screen alarm with big "Snooze" / "Off" buttons.
            .setContentIntent(AlarmRinging.activityIntent(context))
            // While the alarm starts (watchdog in the foreground): screen off or locked opens
            // the full-screen alarm, otherwise a heads-up notification.
            .apply { if (fullScreen) setFullScreenIntent(AlarmRinging.activityIntent(context), true) }
            .addAction(
                0,
                context.getString(R.string.alarm_notification_snooze, snoozeMinutes),
                receiverIntent(context, AlarmActionReceiver.ACTION_PLAYING_SNOOZE),
            )
            .addAction(
                0,
                context.getString(R.string.alarm_notification_off),
                receiverIntent(context, AlarmActionReceiver.ACTION_PLAYING_OFF),
            )
            .build()
        return notification
    }

    fun isPlaying(context: Context): Boolean = prefs(context).getBoolean(KEY_PLAYING, false)

    fun playingSnoozeMinutes(context: Context): Int = prefs(context).getInt(KEY_SNOOZE_MINUTES, 0)

    /** The playing phase is over (any way): forget it. */
    fun endPlaying(context: Context) {
        prefs(context).edit().putBoolean(KEY_PLAYING, false).apply()
    }

    fun removeAlarmNotification(context: Context) {
        NotificationManagerCompat.from(context).cancel(ALARM_NOTIFICATION_ID)
    }

    /**
     * "Snoozing until …" with "Off". Deliberately not swipeable (ongoing): the snooze would
     * otherwise ring with no visible way to cancel it beforehand. Removed centrally by
     * [AlarmScheduler.consumeSnooze] / [AlarmScheduler.cancelSnooze].
     */
    fun showSnoozed(context: Context, triggerAt: Long) {
        val time = DateFormat.getTimeFormat(context).format(Date(triggerAt))
        val notification = builder(context)
            .setContentText(context.getString(R.string.alarm_notification_snoozed, time))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOngoing(true)
            .setShowWhen(false)
            .addAction(
                0,
                context.getString(R.string.alarm_notification_off),
                receiverIntent(context, AlarmActionReceiver.ACTION_CANCEL_SNOOZE),
            )
            .build()
        post(context, AlarmScheduler.SNOOZE_NOTIFICATION_ID, notification)
    }

    private fun post(context: Context, id: Int, notification: Notification): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return try {
            NotificationManagerCompat.from(context).notify(id, notification)
            true
        } catch (e: SecurityException) {
            Log.w(LOG_TAG, "Could not show alarm notification $id", e)
            false
        }
    }

    private fun receiverIntent(context: Context, action: String): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            action.hashCode(),
            Intent(context, AlarmActionReceiver::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
