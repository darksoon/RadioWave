// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import de.darksoon.radiowave.core.player.PlaybackServiceIntents

/**
 * Fallback of Bluetooth autoplay: when Android does not let the radio start on its own
 * (Android 12+ forbids starting a foreground service from the background, and Android 17
 * mutes background audio of services that were not started by the user), a notification
 * offers the start instead. Tapping it is a user action, so the service may start and play.
 */
object BluetoothAutoplayNotice {
    private const val TAG = "BluetoothAutoplay"
    private const val CHANNEL_ID = "radiowave_bluetooth_autoplay"
    // 42 to 47 belong to playback, alarm, podcasts and reminders.
    internal const val NOTIFICATION_ID = 48
    private const val REQUEST_CODE = 4601
    private const val TIMEOUT_MS = 10 * 60_000L

    /** Optional: name of the device that connected (shown in the notification). */
    const val EXTRA_DEVICE_NAME = "de.darksoon.radiowave.extra.BT_DEVICE_NAME"

    /** [startIntent]: the playback-service intent that could not start or play. */
    fun show(context: Context, startIntent: Intent) {
        // The tap is a normal user start: no Bluetooth origin, so the usual feedback applies.
        val tapIntent = Intent(startIntent).apply {
            removeExtra(PlaybackServiceIntents.EXTRA_ORIGIN)
            removeExtra(EXTRA_DEVICE_NAME)
        }
        val pendingIntent = PendingIntent.getForegroundService(
            context,
            REQUEST_CODE,
            tapIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(context.getString(R.string.auto_bt_channel_name))
                .setSound(null, null)
                .build(),
        )
        val device = startIntent.getStringExtra(EXTRA_DEVICE_NAME)?.takeIf { it.isNotBlank() }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon)
            .setContentTitle(
                device?.let { context.getString(R.string.auto_bt_connected_named, it) }
                    ?: context.getString(R.string.auto_bt_connected),
            )
            .setContentText(context.getString(R.string.auto_bt_tap_to_play))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setTimeoutAfter(TIMEOUT_MS)
            .build()
        try {
            if (manager.areNotificationsEnabled()) manager.notify(NOTIFICATION_ID, notification)
        } catch (error: SecurityException) {
            Log.w(TAG, "Notification not allowed", error)
        }
    }
}
