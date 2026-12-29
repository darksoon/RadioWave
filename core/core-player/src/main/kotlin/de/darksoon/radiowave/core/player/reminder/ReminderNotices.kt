// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.reminder

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import de.darksoon.radiowave.core.model.ProgramReminder
import de.darksoon.radiowave.core.player.PlaybackServiceIntents
import de.darksoon.radiowave.core.player.R
import java.util.Date

/**
 * The notification of a programme reminder: an ordinary one, nothing rings, opens or plays by
 * itself. "Listen now" starts the playback service directly, like a widget tap: a tap on a
 * notification lets a `mediaPlayback` service start from the background (Android 12+/17), also
 * when the app is closed, and playback follows the usual rules (Wi-Fi only, stream quality).
 */
object ReminderNotices {
    private const val LOG_TAG = "RadioWaveReminder"
    const val CHANNEL_ID = "radiowave_program_reminders"

    /** One ID, one tag per reminder: several can be shown side by side. */
    const val NOTIFICATION_ID = 47
    private const val ACTION_OPEN_REQUEST = 4701
    private const val ACTION_LISTEN_REQUEST = 4702

    /** Notifications of the app and this channel are allowed. */
    fun canShow(context: Context): Boolean {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled() || !hasPermission(context)) return false
        // Null until the first reminder was shown or saved.
        val channel = manager.getNotificationChannelCompat(CHANNEL_ID) ?: return true
        return channel.importance != NotificationManagerCompat.IMPORTANCE_NONE
    }

    fun hasPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /** System page with the notification switches of this app. */
    fun settingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** False when Android did not let it through. */
    fun show(context: Context, reminder: ProgramReminder): Boolean {
        if (!canShow(context)) {
            // The overview in the settings tells the user that notifications are off.
            Log.w(LOG_TAG, "Notifications are off, reminder not shown")
            return false
        }
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(context.getString(R.string.program_reminder_channel_name))
                .setDescription(context.getString(R.string.program_reminder_channel_description))
                .build(),
        )
        val plannedAt = reminder.plannedAtMs ?: System.currentTimeMillis()
        val time = DateFormat.getTimeFormat(context).format(Date(plannedAt))
        val title = reminder.title.trim()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon)
            .setContentTitle(title.ifEmpty { reminder.stationName })
            .setContentText(
                if (title.isEmpty()) {
                    context.getString(R.string.program_reminder_text_plain, time)
                } else {
                    context.getString(R.string.program_reminder_text, time, reminder.stationName)
                },
            )
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setWhen(plannedAt)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent(context))
            .addAction(0, context.getString(R.string.program_reminder_listen), listenIntent(context, reminder))
            .build()
        return try {
            manager.notify(reminder.id, NOTIFICATION_ID, notification)
            true
        } catch (e: SecurityException) {
            Log.w(LOG_TAG, "Could not show the reminder", e)
            false
        }
    }

    fun dismiss(context: Context, reminderId: String) {
        NotificationManagerCompat.from(context).cancel(reminderId, NOTIFICATION_ID)
    }

    private fun openAppIntent(context: Context): PendingIntent? =
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(
                context,
                ACTION_OPEN_REQUEST,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

    private fun listenIntent(context: Context, reminder: ProgramReminder): PendingIntent {
        val station = PlaybackServiceIntents.putStationExtras(
            target = Intent(),
            uuid = reminder.stationUuid,
            name = reminder.stationName,
            streamUrl = reminder.streamUrl,
            faviconUrl = reminder.faviconUrl,
            homepageUrl = reminder.homepageUrl,
            country = reminder.country,
        )
        val intent = PlaybackServiceIntents.playStation(context, station)
            // Extras don't tell PendingIntents apart, the data does: one per reminder.
            .setData(Uri.fromParts("radiowave-reminder", reminder.id, null))
            .putExtra(PlaybackServiceIntents.EXTRA_REMINDER_ID, reminder.id)
        return PendingIntent.getForegroundService(
            context,
            ACTION_LISTEN_REQUEST,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
