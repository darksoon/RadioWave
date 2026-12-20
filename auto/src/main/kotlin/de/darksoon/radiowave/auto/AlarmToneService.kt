// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Owns the radio alarm's own notification and the fallback alarm tone.
 *
 * Deliberately separate from the Media3 playback service: Media3 moves that service in and out
 * of the foreground with its media notification on every player event, which would take the
 * stop button away (or the foreground state) while the tone rings.
 *
 * Lifecycle: ARM right when the alarm fires (still inside the alarm's foreground-start
 * exemption) shows "starting the station"; DISARM when the stream plays; RING plays the
 * system alarm tone with a stop button; STOP (button or swipe) ends it. A safety timeout ends
 * the service in any case.
 */
class AlarmToneService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var tone: Ringtone? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val safetyStop = Runnable { finish() }
    private val keepRinging = object : Runnable {
        override fun run() {
            val current = tone ?: return
            // Android 8.x has no looping ringtone: restart it.
            if (!current.isPlaying) current.play()
            handler.postDelayed(this, TONE_CHECK_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_ARM -> {
                if (!enterForeground(notification(getString(R.string.alarm_notification_starting), withStop = false))) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                acquireWakeLock()
                scheduleSafetyStop(ARMED_TIMEOUT_MS)
            }
            ACTION_RING -> ring()
            ACTION_DISARM, ACTION_STOP -> finish()
            else -> {
                // Restarted by the system or unknown action: nothing to do.
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun ring() {
        // Only an armed (foreground) service may ring; never start the tone unannounced.
        if (wakeLock == null) {
            stopSelf()
            return
        }
        val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val ringtone = uri?.let { RingtoneManager.getRingtone(this, it) }
        if (ringtone == null) {
            Log.w(LOG_TAG, "No alarm tone available")
            finish()
            return
        }
        ringtone.audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) ringtone.isLooping = true
        tone?.stop()
        tone = ringtone
        // Already foreground (ARM); this only swaps in the text with the stop button.
        enterForeground(notification(getString(R.string.alarm_notification_fallback), withStop = true))
        ringtone.play()
        handler.removeCallbacks(keepRinging)
        handler.postDelayed(keepRinging, TONE_CHECK_MS)
        scheduleSafetyStop(TONE_TIMEOUT_MS)
    }

    private fun finish() {
        handler.removeCallbacks(keepRinging)
        handler.removeCallbacks(safetyStop)
        tone?.stop()
        tone = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        tone?.stop()
        tone = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        super.onDestroy()
    }

    private fun scheduleSafetyStop(delayMs: Long) {
        handler.removeCallbacks(safetyStop)
        handler.postDelayed(safetyStop, delayMs)
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RadioWave:alarmTone")
            ?.apply {
                setReferenceCounted(false)
                acquire(ARMED_TIMEOUT_MS + TONE_TIMEOUT_MS)
            }
    }

    private fun enterForeground(notification: Notification): Boolean = try {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
        true
    } catch (e: RuntimeException) {
        Log.w(LOG_TAG, "Could not enter foreground", e)
        false
    }

    private fun notification(text: String, withStop: Boolean): Notification {
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName(getString(R.string.alarm_channel_name))
                .setSound(null, null)
                .build(),
        )
        val stopIntent = PendingIntent.getService(
            this,
            STOP_REQUEST_CODE,
            Intent(this, AlarmToneService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon)
            .setContentTitle(getString(R.string.alarm_notification_title))
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (withStop) {
            builder.setDeleteIntent(stopIntent)
            builder.addAction(0, getString(R.string.alarm_notification_stop), stopIntent)
        }
        return builder.build()
    }

    companion object {
        private const val LOG_TAG = "RadioWaveAlarm"
        private const val CHANNEL_ID = "radiowave_alarm"
        private const val NOTIFICATION_ID = 43
        private const val STOP_REQUEST_CODE = 0x4A1B
        private const val ACTION_ARM = "de.darksoon.radiowave.alarm.ARM"
        private const val ACTION_RING = "de.darksoon.radiowave.alarm.RING"
        private const val ACTION_DISARM = "de.darksoon.radiowave.alarm.DISARM"
        private const val ACTION_STOP = "de.darksoon.radiowave.alarm.STOP"
        private const val TONE_CHECK_MS = 1_000L
        /** Stream wait (30 s) + fade-in with generous headroom. */
        private const val ARMED_TIMEOUT_MS = 2 * 60_000L
        private const val TONE_TIMEOUT_MS = 5 * 60_000L

        /** Must be called while the alarm's foreground-start exemption still holds. */
        fun arm(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, intent(context, ACTION_ARM))
            true
        } catch (e: RuntimeException) {
            Log.w(LOG_TAG, "Could not start the alarm tone service", e)
            false
        }

        /** The station plays: remove the alarm notification. */
        fun disarm(context: Context) = send(context, ACTION_DISARM)

        /** The station did not start: ring the system alarm tone. */
        fun ring(context: Context) = send(context, ACTION_RING)

        private fun send(context: Context, action: String) {
            // The service runs in the foreground (armed), so a plain start is allowed.
            runCatching { context.startService(intent(context, action)) }
                .onFailure { Log.w(LOG_TAG, "Could not reach the alarm tone service ($action)", it) }
        }

        private fun intent(context: Context, action: String) =
            Intent(context, AlarmToneService::class.java).setAction(action)
    }
}
