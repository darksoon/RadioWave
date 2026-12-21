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
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import de.darksoon.radiowave.core.model.AlarmSchedule

/**
 * Foreground part of the radio alarm: the notification while the station starts and the
 * fallback alarm tone with "Snooze / Off" (notification ID 43).
 *
 * Deliberately separate from the Media3 playback service: Media3 moves that service in and out
 * of the foreground with its media notification (ID 42) on every player event, which would
 * take the buttons away (or the foreground state) while the tone rings.
 *
 * Foreground only while it has something to do itself: ARM (right when the alarm fires,
 * still inside the alarm's foreground-start exemption) until the station plays, and while the
 * tone rings. When the station plays it detaches its notification, replaces it with the plain
 * "Snooze / Off" one ([AlarmNotices.showPlaying], buttons go to [AlarmActionReceiver]) and
 * stops. Transitions: [AlarmFlow]. A safety timeout ends the service in any case.
 */
class AlarmToneService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var phase = AlarmPhase.IDLE
    private var snoozeMinutes = AlarmSchedule.DEFAULT_SNOOZE_MINUTES
    private var tone: Ringtone? = null
    /** The tone is wanted but silenced for a phone call. */
    private var pausedForCall = false
    /** elapsedRealtime when the tone started; caps the alarm including call pauses. */
    private var ringStartedAt = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private val safetyStop = Runnable { command(AlarmCommand.TIMEOUT, null) }
    private val keepRinging = object : Runnable {
        override fun run() {
            val action = AlarmTonePolicy.next(
                inCall = AlarmCalls.isCallActive(this@AlarmToneService),
                pausedForCall = pausedForCall,
                sinceRingStartMs = SystemClock.elapsedRealtime() - ringStartedAt,
            )
            when (action) {
                ToneAction.PAUSE -> {
                    // Never ring into a call. The safety timer waits too, otherwise a long
                    // call would end the alarm without it ever being heard.
                    pausedForCall = true
                    tone?.stop()
                    tone = null
                    handler.removeCallbacks(safetyStop)
                    acquireWakeLock(AlarmTonePolicy.MAX_SPAN_MS)
                }
                ToneAction.STAY_PAUSED -> Unit
                ToneAction.RESUME -> {
                    pausedForCall = false
                    tone = createTone()?.also { it.play() }
                    scheduleSafetyStop(TONE_TIMEOUT_MS)
                }
                ToneAction.END -> {
                    command(AlarmCommand.TIMEOUT, null)
                    return
                }
                // Android 8.x has no looping ringtone: restart it.
                ToneAction.RING -> tone?.let { if (!it.isPlaying) it.play() }
            }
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
            ACTION_RING -> command(AlarmCommand.RING, intent)
            ACTION_PLAYING -> command(AlarmCommand.PLAYING, intent)
            ACTION_DISARM -> command(AlarmCommand.DISARM, intent)
            ACTION_SNOOZE -> command(AlarmCommand.SNOOZE, intent)
            ACTION_STOP -> command(AlarmCommand.OFF, intent)
            ACTION_DISMISS -> command(AlarmCommand.DISMISS, intent)
            // Restarted by the system or unknown action: nothing to do.
            else -> if (phase == AlarmPhase.IDLE) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun arm() {
        if (!enterForeground(notification(getString(R.string.alarm_notification_starting), withButtons = false))) {
            stopSelf()
            return
        }
        stopTone()
        phase = AlarmPhase.ARMED
        AlarmRinging.set(AlarmRinging.State(AlarmRinging.Phase.STARTING, null, snoozeMinutes))
        acquireWakeLock()
        scheduleSafetyStop(ARMED_TIMEOUT_MS)
    }

    private fun command(cmd: AlarmCommand, intent: Intent?) {
        val step = AlarmFlow.step(phase, cmd)
        phase = step.next
        if (step.stopTone) stopTone()
        if (step.startTone && !startTone()) {
            // No alarm tone on this device: nothing left to wake with.
            command(AlarmCommand.OFF, null)
            return
        }
        AlarmRinging.set(
            when {
                step.showPlaying -> AlarmRinging.State(
                    AlarmRinging.Phase.PLAYING,
                    intent?.getStringExtra(EXTRA_STATION_NAME),
                    snoozeMinutes,
                )
                phase == AlarmPhase.RINGING -> AlarmRinging.State(AlarmRinging.Phase.TONE, null, snoozeMinutes)
                phase == AlarmPhase.ARMED -> AlarmRinging.state.value
                else -> null
            },
        )
        // Radio, snooze registration, volume (the service never plays the radio itself).
        AlarmActionReceiver.perform(this, step.copy(removeNotification = false), snoozeMinutes, stopRadio = {})
        if (!step.endService) return
        handler.removeCallbacks(keepRinging)
        handler.removeCallbacks(safetyStop)
        releaseWakeLock()
        if (step.showPlaying) {
            // Keep the notification (no remove/post race on ID 43), then swap its content for
            // the plain "Snooze / Off" one. Leaving the foreground: the station plays in the
            // Media3 service, nothing to do here any more.
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            val shown = AlarmNotices.showPlaying(this, intent?.getStringExtra(EXTRA_STATION_NAME), snoozeMinutes)
            if (!shown) AlarmNotices.removeAlarmNotification(this)
        } else {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    /**
     * The system alarm tone as an alarm sound (USAGE_ALARM): alarm volume, and Android plays
     * alarm sounds on the speaker too when headphones are connected.
     */
    private fun createTone(): Ringtone? {
        val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val ringtone = uri?.let { RingtoneManager.getRingtone(this, it) } ?: return null
        ringtone.audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) ringtone.isLooping = true
        return ringtone
    }

    private fun startTone(): Boolean {
        val ringtone = createTone()
        if (ringtone == null) {
            Log.w(LOG_TAG, "No alarm tone available")
            return false
        }
        tone?.stop()
        tone = ringtone
        pausedForCall = false
        ringStartedAt = SystemClock.elapsedRealtime()
        // Already foreground (ARM); this only swaps in the text with the buttons.
        enterForeground(notification(getString(R.string.alarm_notification_fallback), withButtons = true))
        ringtone.play()
        handler.removeCallbacks(keepRinging)
        handler.postDelayed(keepRinging, TONE_CHECK_MS)
        scheduleSafetyStop(TONE_TIMEOUT_MS)
        return true
    }

    private fun stopTone() {
        handler.removeCallbacks(keepRinging)
        tone?.stop()
        tone = null
        pausedForCall = false
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        tone?.stop()
        tone = null
        releaseWakeLock()
        // Starting or ringing ends with this service; a playing alarm lives on without it.
        if (AlarmRinging.state.value?.phase != AlarmRinging.Phase.PLAYING) AlarmRinging.set(null)
        super.onDestroy()
    }

    private fun scheduleSafetyStop(delayMs: Long) {
        handler.removeCallbacks(safetyStop)
        handler.postDelayed(safetyStop, delayMs)
    }

    /** (Re-)acquires the wake lock for [timeoutMs]; not reference counted. */
    private fun acquireWakeLock(timeoutMs: Long = ARMED_TIMEOUT_MS + TONE_TIMEOUT_MS) {
        val lock = wakeLock ?: getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RadioWave:alarmTone")
            ?.apply { setReferenceCounted(false) }
            ?: return
        lock.acquire(timeoutMs)
        wakeLock = lock
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    private fun enterForeground(notification: Notification): Boolean = try {
        ServiceCompat.startForeground(
            this,
            AlarmNotices.ALARM_NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
        true
    } catch (e: RuntimeException) {
        Log.w(LOG_TAG, "Could not enter foreground", e)
        false
    }

    private fun notification(text: String, withButtons: Boolean): Notification {
        val screen = AlarmRinging.activityIntent(this)
        val builder = AlarmNotices.builder(this)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            // Lock screen / screen off: opens the full-screen alarm. Screen in use, or no
            // full-screen access (Android 14+): Android shows a heads-up notification instead.
            .setFullScreenIntent(screen, true)
            .setContentIntent(screen)
        if (withButtons) {
            val stopIntent = serviceIntent(this, ACTION_STOP, STOP_REQUEST_CODE)
            // Swiping the ringing tone away silences it.
            builder.setDeleteIntent(serviceIntent(this, ACTION_DISMISS, DISMISS_REQUEST_CODE))
            builder.addAction(
                0,
                getString(R.string.alarm_notification_snooze, snoozeMinutes),
                serviceIntent(this, ACTION_SNOOZE, SNOOZE_REQUEST_CODE),
            )
            builder.addAction(0, getString(R.string.alarm_notification_off), stopIntent)
        }
        return builder.build()
    }

    companion object {
        private const val LOG_TAG = "RadioWaveAlarm"
        private const val STOP_REQUEST_CODE = 0x4A1B
        private const val SNOOZE_REQUEST_CODE = 0x4A1D
        private const val DISMISS_REQUEST_CODE = 0x4A1E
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

        /** "Snooze" or "Off" of the ringing tone, for the full-screen alarm. */
        internal fun buttonIntent(context: Context, snooze: Boolean): Intent =
            intent(context, if (snooze) ACTION_SNOOZE else ACTION_STOP)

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

        /** The station plays: plain "Snooze / Off" notification, the service ends. */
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
    }
}
