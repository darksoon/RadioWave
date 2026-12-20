// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.text.format.DateFormat
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import de.darksoon.radiowave.core.model.AlarmSchedule
import de.darksoon.radiowave.core.player.AlarmScheduler
import de.darksoon.radiowave.core.player.RadioPlayerManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.Date
import javax.inject.Inject

/**
 * Owns the radio alarm's own notification (ID 43), the fallback alarm tone and snoozing.
 *
 * Deliberately separate from the Media3 playback service: Media3 moves that service in and out
 * of the foreground with its media notification (ID 42) on every player event, which would
 * take the buttons away (or the foreground state) while the alarm rings.
 *
 * Lifecycle: ARM right when the alarm fires (still inside the alarm's foreground-start
 * exemption) shows "starting the station". Then either PLAYING (the station plays: "Snooze /
 * Off" for [PLAYING_NOTIFICATION_MS], while the radio keeps playing) or RING (the system alarm
 * tone with "Snooze / Off"), or DISARM (alarm skipped). SNOOZE stops radio/tone and registers
 * a one-time alarm via [AlarmScheduler.snooze]; a plain notification "Snoozing until …" stays
 * (its "Off" goes to [AlarmActionReceiver]). STOP ("Off") stops radio/tone and restores the
 * media volume ([AlarmVolumeStore]). A safety timeout ends the service in any case.
 */
@AndroidEntryPoint
class AlarmToneService : Service() {
    @Inject
    lateinit var radioPlayerManager: RadioPlayerManager

    private enum class Mode { IDLE, ARMED, RINGING, PLAYING }

    private val handler = Handler(Looper.getMainLooper())
    private val scope = MainScope()
    private var mode = Mode.IDLE
    private var snoozeMinutes = AlarmSchedule.DEFAULT_SNOOZE_MINUTES
    private var tone: Ringtone? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var radioWatch: Job? = null
    private val safetyStop = Runnable { dismiss() }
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
        intent?.getIntExtra(EXTRA_SNOOZE_MINUTES, 0)?.takeIf { it > 0 }?.let {
            snoozeMinutes = AlarmSchedule.sanitizeSnoozeMinutes(it)
        }
        when (intent?.action) {
            ACTION_ARM -> arm()
            ACTION_RING -> ring()
            ACTION_PLAYING -> playing(intent.getStringExtra(EXTRA_STATION_NAME))
            ACTION_SNOOZE -> snooze()
            ACTION_STOP -> off()
            ACTION_DISARM, ACTION_DISMISS -> dismiss()
            else -> {
                // Restarted by the system or unknown action: nothing to do.
                if (mode == Mode.IDLE) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun arm() {
        val notification = notification(getString(R.string.alarm_notification_starting), withButtons = false)
        if (!enterForeground(notification)) {
            stopSelf()
            return
        }
        stopTone()
        stopRadioWatch()
        mode = Mode.ARMED
        acquireWakeLock()
        scheduleSafetyStop(ARMED_TIMEOUT_MS)
    }

    private fun ring() {
        // Only an armed (foreground) service may ring; never start the tone unannounced.
        if (mode != Mode.ARMED) {
            if (mode == Mode.IDLE) stopSelf()
            return
        }
        val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val ringtone = uri?.let { RingtoneManager.getRingtone(this, it) }
        if (ringtone == null) {
            Log.w(LOG_TAG, "No alarm tone available")
            dismiss()
            return
        }
        ringtone.audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) ringtone.isLooping = true
        tone?.stop()
        tone = ringtone
        mode = Mode.RINGING
        // Already foreground (ARM); this only swaps in the text with the buttons.
        enterForeground(notification(getString(R.string.alarm_notification_fallback), withButtons = true))
        ringtone.play()
        handler.removeCallbacks(keepRinging)
        handler.postDelayed(keepRinging, TONE_CHECK_MS)
        scheduleSafetyStop(TONE_TIMEOUT_MS)
    }

    /** The station plays: keep "Snooze / Off" around for a few minutes. */
    private fun playing(stationName: String?) {
        if (mode != Mode.ARMED) {
            if (mode == Mode.IDLE) stopSelf()
            return
        }
        mode = Mode.PLAYING
        val text = stationName?.takeIf { it.isNotBlank() }
            ?.let { getString(R.string.alarm_notification_playing, it) }
            ?: getString(R.string.alarm_notification_playing_generic)
        enterForeground(notification(text, withButtons = true, swipeDismisses = true))
        // ExoPlayer's own wake lock keeps the stream going from here.
        releaseWakeLock()
        scheduleSafetyStop(PLAYING_NOTIFICATION_MS)
        watchRadio()
    }

    /** The radio was stopped or paused elsewhere (app, media notification): our buttons are moot. */
    private fun watchRadio() {
        stopRadioWatch()
        radioWatch = scope.launch {
            radioPlayerManager.playerState.collectLatest { state ->
                if (state.isPlaying || state.isLoading || state.isBuffering) return@collectLatest
                delay(RADIO_STOPPED_GRACE_MS)
                dismiss()
            }
        }
    }

    private fun snooze() {
        if (mode != Mode.RINGING && mode != Mode.PLAYING) {
            if (mode == Mode.IDLE) stopSelf()
            return
        }
        val wasPlaying = mode == Mode.PLAYING
        stopTone()
        stopRadioWatch()
        if (wasPlaying) stopRadio()
        val triggerAt = AlarmScheduler.snooze(this, snoozeMinutes)
        if (triggerAt == null) {
            // No exact-alarm access (anymore): a snooze that never rings would be worse
            // than none, so this acts like "Off".
            Log.w(LOG_TAG, "Snooze not possible, ending the alarm")
            AlarmVolumeStore.restore(this)
            end()
            return
        }
        // The alarm volume record stays: the snoozed alarm sets it again, "Off" restores.
        end()
        postSnoozeNotice(triggerAt)
    }

    /** "Off": silence the alarm (tone or the alarm's radio) and give the volume back. */
    private fun off() {
        val wasPlaying = mode == Mode.PLAYING
        stopTone()
        stopRadioWatch()
        if (wasPlaying) stopRadio()
        AlarmScheduler.cancelSnooze(this)
        AlarmVolumeStore.restore(this)
        end()
    }

    /** Ends our part without touching the radio (timeout, swipe, radio stopped elsewhere). */
    private fun dismiss() {
        val endsAlarm = mode != Mode.IDLE
        stopTone()
        stopRadioWatch()
        // A ringing tone that times out is the end of this alarm: keep the volume as is.
        if (endsAlarm) AlarmVolumeStore.clear(this)
        end()
    }

    private fun end() {
        handler.removeCallbacks(keepRinging)
        handler.removeCallbacks(safetyStop)
        releaseWakeLock()
        mode = Mode.IDLE
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopRadio() {
        // Only the radio: a podcast the user started meanwhile is left alone.
        runCatching { radioPlayerManager.stop(pauseOtherPlayers = false) }
            .onFailure { Log.w(LOG_TAG, "Could not stop the alarm stream", it) }
    }

    private fun stopTone() {
        handler.removeCallbacks(keepRinging)
        tone?.stop()
        tone = null
    }

    private fun stopRadioWatch() {
        radioWatch?.cancel()
        radioWatch = null
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        tone?.stop()
        tone = null
        releaseWakeLock()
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

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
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

    private fun notification(
        text: String,
        withButtons: Boolean,
        swipeDismisses: Boolean = false,
    ): Notification {
        val builder = baseNotification(this)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
        if (withButtons) {
            val stopIntent = serviceIntent(this, ACTION_STOP, STOP_REQUEST_CODE)
            val snoozeIntent = serviceIntent(this, ACTION_SNOOZE, SNOOZE_REQUEST_CODE)
            // Swiping the tone away silences it; swiping the playing radio only hides the buttons.
            builder.setDeleteIntent(
                if (swipeDismisses) serviceIntent(this, ACTION_DISMISS, DISMISS_REQUEST_CODE) else stopIntent,
            )
            builder.addAction(0, getString(R.string.alarm_notification_snooze, snoozeMinutes), snoozeIntent)
            builder.addAction(0, getString(R.string.alarm_notification_off), stopIntent)
        }
        return builder.build()
    }

    /** Plain (not foreground) notification while snoozing; its "Off" ends the snooze. */
    private fun postSnoozeNotice(triggerAt: Long) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val time = DateFormat.getTimeFormat(this).format(Date(triggerAt))
        val cancel = PendingIntent.getBroadcast(
            this,
            CANCEL_SNOOZE_REQUEST_CODE,
            Intent(this, AlarmActionReceiver::class.java).setAction(AlarmActionReceiver.ACTION_CANCEL_SNOOZE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = baseNotification(this)
            .setContentText(getString(R.string.alarm_notification_snoozed, time))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOngoing(false)
            .setShowWhen(false)
            .addAction(0, getString(R.string.alarm_notification_off), cancel)
            .build()
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            Log.w(LOG_TAG, "Could not show the snooze notification", e)
        }
    }

    companion object {
        private const val LOG_TAG = "RadioWaveAlarm"
        private const val CHANNEL_ID = "radiowave_alarm"
        private const val NOTIFICATION_ID = 43
        private const val STOP_REQUEST_CODE = 0x4A1B
        private const val SNOOZE_REQUEST_CODE = 0x4A1D
        private const val DISMISS_REQUEST_CODE = 0x4A1E
        private const val CANCEL_SNOOZE_REQUEST_CODE = 0x4A1F
        private const val ACTION_ARM = "de.darksoon.radiowave.alarm.ARM"
        private const val ACTION_RING = "de.darksoon.radiowave.alarm.RING"
        private const val ACTION_PLAYING = "de.darksoon.radiowave.alarm.PLAYING"
        private const val ACTION_DISARM = "de.darksoon.radiowave.alarm.DISARM"
        private const val ACTION_STOP = "de.darksoon.radiowave.alarm.STOP"
        private const val ACTION_SNOOZE = "de.darksoon.radiowave.alarm.SNOOZE"
        private const val ACTION_DISMISS = "de.darksoon.radiowave.alarm.DISMISS"
        private const val EXTRA_SNOOZE_MINUTES = "de.darksoon.radiowave.alarm.extra.SNOOZE_MINUTES"
        private const val EXTRA_STATION_NAME = "de.darksoon.radiowave.alarm.extra.STATION_NAME"
        private const val TONE_CHECK_MS = 1_000L
        /** Stream wait (30 s) + fade-in with generous headroom. */
        private const val ARMED_TIMEOUT_MS = 2 * 60_000L
        private const val TONE_TIMEOUT_MS = 5 * 60_000L
        /** How long "Snooze / Off" stays while the station plays. */
        private const val PLAYING_NOTIFICATION_MS = 10 * 60_000L
        /** Paused/stopped radio for this long ends the playing notification. */
        private const val RADIO_STOPPED_GRACE_MS = 5_000L

        /** Must be called while the alarm's foreground-start exemption still holds. */
        fun arm(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, intent(context, ACTION_ARM))
            true
        } catch (e: RuntimeException) {
            Log.w(LOG_TAG, "Could not start the alarm tone service", e)
            false
        }

        /** The alarm is skipped (off, phone call): remove the alarm notification. */
        fun disarm(context: Context) = send(context, intent(context, ACTION_DISARM))

        /** The station plays: show "Snooze / Off" for a while. */
        fun playing(context: Context, snoozeMinutes: Int, stationName: String?) = send(
            context,
            intent(context, ACTION_PLAYING)
                .putExtra(EXTRA_SNOOZE_MINUTES, snoozeMinutes)
                .putExtra(EXTRA_STATION_NAME, stationName),
        )

        /** The station did not start: ring the system alarm tone. */
        fun ring(context: Context, snoozeMinutes: Int) = send(
            context,
            intent(context, ACTION_RING).putExtra(EXTRA_SNOOZE_MINUTES, snoozeMinutes),
        )

        /** Removes the "Snoozing until …" notification (the snooze rings or was turned off). */
        fun clearSnoozeNotice(context: Context) {
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
        }

        private fun send(context: Context, intent: Intent) {
            // The service runs in the foreground (armed), so a plain start is allowed.
            runCatching { context.startService(intent) }
                .onFailure { Log.w(LOG_TAG, "Could not reach the alarm tone service (${intent.action})", it) }
        }

        private fun intent(context: Context, action: String) =
            Intent(context, AlarmToneService::class.java).setAction(action)

        private fun serviceIntent(context: Context, action: String, requestCode: Int): PendingIntent =
            PendingIntent.getService(
                context,
                requestCode,
                intent(context, action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        private fun baseNotification(context: Context): NotificationCompat.Builder {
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
    }
}
