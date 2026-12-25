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
import de.darksoon.radiowave.core.data.crash.CrashRecorder
import de.darksoon.radiowave.core.data.crash.CrashStep
import de.darksoon.radiowave.core.model.AlarmSchedule

/**
 * Foreground part of the radio alarm: the notification while the station starts and the
 * fallback alarm tone with "Snooze / Off" (notification ID 43).
 *
 * Deliberately separate from the Media3 playback service: Media3 moves that service in and out
 * of the foreground with its media notification (ID 42) on every player event, which would
 * take the buttons away (or the foreground state) while the tone rings.
 *
 * Started (ARM) synchronously in the start command of the alarm, inside the alarm's
 * foreground-start exemption; a later start from the background may be refused. When the
 * station plays it shows "Snooze / Off" (buttons go to [AlarmActionReceiver]) as its own
 * foreground notification with the full-screen alarm and watches the first minutes
 * ([WATCH_SERVICE_MS]): if the stream breaks off, the fallback tone rings from here. Then it
 * detaches the notification as a plain one ([AlarmNotices.showPlaying]) and stops.
 * Transitions: [AlarmFlow]. A safety timeout ends the service in any case.
 */
class AlarmToneService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var phase = AlarmPhase.IDLE
    private var snoozeMinutes = AlarmSchedule.DEFAULT_SNOOZE_MINUTES
    private var tone: AlarmTone? = null
    /** The tone is wanted but silenced for a phone call. */
    private var pausedForCall = false
    /** elapsedRealtime when the tone started; caps the alarm including call pauses. */
    private var ringStartedAt = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private val safetyStop = Runnable { command(AlarmCommand.TIMEOUT, null) }
    private val watchEnd = Runnable { command(AlarmCommand.WATCH_END, null) }
    private var stationName: String? = null
    private var toneCause = AlarmToneCause.UNREACHABLE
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
        CrashRecorder.step(CrashStep.ALARM_TONE_SERVICE_START)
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
            ACTION_ENDED_ELSEWHERE -> command(AlarmCommand.ENDED_ELSEWHERE, intent)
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
        val previous = phase
        val step = AlarmFlow.step(phase, cmd)
        phase = step.next
        intent?.getStringExtra(EXTRA_STATION_NAME)?.let { stationName = it }
        intent?.getStringExtra(EXTRA_TONE_CAUSE)?.let { name ->
            toneCause = AlarmToneCause.entries.firstOrNull { it.name == name } ?: AlarmToneCause.UNREACHABLE
        }
        if (step.stopTone) stopTone()
        if (previous == AlarmPhase.PLAYING && step.next != AlarmPhase.PLAYING) stopWatch()
        if (step.startTone) {
            // From the watched playing phase: its receiver buttons are over, the tone's own take over.
            if (previous == AlarmPhase.PLAYING) AlarmNotices.endPlaying(this)
            if (!startTone()) {
                // No alarm tone on this device: nothing left to wake with.
                command(AlarmCommand.OFF, null)
                return
            }
        }
        AlarmRinging.set(
            when (phase) {
                AlarmPhase.PLAYING -> AlarmRinging.State(AlarmRinging.Phase.PLAYING, stationName, snoozeMinutes)
                AlarmPhase.RINGING -> AlarmRinging.State(AlarmRinging.Phase.TONE, null, snoozeMinutes, toneCause)
                AlarmPhase.ARMED -> AlarmRinging.state.value
                AlarmPhase.IDLE -> null
            },
        )
        // Radio, snooze registration, volume (the service never plays the radio itself). An
        // alarm ended by the receiver had all of that done there already.
        if (cmd != AlarmCommand.ENDED_ELSEWHERE) {
            AlarmActionReceiver.perform(this, step.copy(removeNotification = false), snoozeMinutes, stopRadio = {})
        }
        if (step.showPlaying && !step.endService) {
            startWatch()
            return
        }
        // An alarm that is over always ends the service, also from the watched playing phase.
        if (!step.endService && step.next != AlarmPhase.IDLE) return
        handler.removeCallbacks(keepRinging)
        handler.removeCallbacks(safetyStop)
        stopWatch()
        releaseWakeLock()
        if (step.showPlaying) {
            // Keep the notification (no remove/post race on ID 43), then post it again as a
            // plain notification. Leaving the foreground: the station plays in the Media3
            // service, nothing to do here any more.
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
            val shown = AlarmNotices.showPlaying(this, stationName, snoozeMinutes)
            if (!shown) AlarmNotices.removeAlarmNotification(this)
        } else {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        stopSelf()
    }

    /**
     * The station plays: "Snooze / Off" becomes this service's foreground notification, and the
     * service stays for [WATCH_SERVICE_MS] so the fallback tone can still ring (from the
     * foreground, audible) if the stream breaks off ([AlarmStreamWatch]). Started inside the
     * alarm's foreground-start exemption, so no new start is needed later.
     */
    private fun startWatch() {
        handler.removeCallbacks(safetyStop)
        AlarmNotices.markPlaying(this, snoozeMinutes)
        enterForeground(AlarmNotices.playingNotification(this, stationName, snoozeMinutes, fullScreen = true))
        // The radio plays with ExoPlayer's own wake lock.
        releaseWakeLock()
        watching = true
        handler.removeCallbacks(watchEnd)
        handler.postDelayed(watchEnd, WATCH_SERVICE_MS)
    }

    private fun stopWatch() {
        handler.removeCallbacks(watchEnd)
        watching = false
    }

    /**
     * The system alarm tone as an alarm sound (USAGE_ALARM): alarm volume, and Android plays
     * alarm sounds on the speaker too when headphones are connected.
     */
    private fun createTone(): AlarmTone? = toneFactory?.invoke(this) ?: systemTone()?.let(::RingtoneTone)

    private fun systemTone(): Ringtone? {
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
        // Also when it comes from the playing phase, which released the lock.
        acquireWakeLock()
        ringStartedAt = SystemClock.elapsedRealtime()
        // Already foreground (ARM); this only swaps in the text with the buttons.
        enterForeground(notification(getString(toneCause.textRes), withButtons = true))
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
        CrashRecorder.step(CrashStep.ALARM_TONE_SERVICE_DESTROYED)
        handler.removeCallbacksAndMessages(null)
        tone?.stop()
        tone = null
        releaseWakeLock()
        watching = false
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
        CrashRecorder.step(CrashStep.ALARM_TONE_FOREGROUND)
        true
    } catch (e: RuntimeException) {
        CrashRecorder.step(CrashStep.ALARM_TONE_FOREGROUND_REFUSED)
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
        private const val ACTION_ENDED_ELSEWHERE = "de.darksoon.radiowave.alarm.ENDED_ELSEWHERE"

        /**
         * How long the service watches the playing station from the foreground: the stream
         * watch window plus the time a break-off needs to count as lost, with headroom.
         */
        internal const val WATCH_SERVICE_MS = AlarmStreamWatch.WATCH_MS + AlarmStreamWatch.LOST_MS + 30_000L

        /** True while the service watches a playing alarm in the foreground. */
        @Volatile
        internal var watching = false
            private set

        /** The receiver ended the playing alarm: the watchdog leaves with the notification. */
        internal fun endedElsewhere(context: Context) {
            if (watching) send(context, intent(context, ACTION_ENDED_ELSEWHERE))
        }
        private const val EXTRA_SNOOZE_MINUTES = "de.darksoon.radiowave.alarm.extra.SNOOZE_MINUTES"
        private const val EXTRA_TONE_CAUSE = "de.darksoon.radiowave.alarm.extra.TONE_CAUSE"
        private const val EXTRA_STATION_NAME = "de.darksoon.radiowave.alarm.extra.STATION_NAME"
        private const val TONE_CHECK_MS = 1_000L
        /** Stream wait (30 s) + fade-in with generous headroom. */
        private const val ARMED_TIMEOUT_MS = 2 * 60_000L
        private const val TONE_TIMEOUT_MS = 5 * 60_000L

        /** Tests only: replaces the system alarm tone (Robolectric has none). */
        @androidx.annotation.VisibleForTesting
        internal var toneFactory: ((Context) -> AlarmTone?)? = null

        /** "Snooze" or "Off" of the ringing tone, for the full-screen alarm. */
        internal fun buttonIntent(context: Context, snooze: Boolean): Intent =
            intent(context, if (snooze) ACTION_SNOOZE else ACTION_STOP)

        /** Must be called while the alarm's foreground-start exemption still holds. */
        fun arm(context: Context): Boolean = try {
            CrashRecorder.step(CrashStep.ASK_FGS_ALARM_TONE)
            ContextCompat.startForegroundService(context, intent(context, ACTION_ARM))
            true
        } catch (e: RuntimeException) {
            Log.w(LOG_TAG, "Could not start the alarm tone service", e)
            false
        }

        /**
         * The alarm fired: arm right away, in the start command of the alarm (see [arm]),
         * without waiting for the settings; [disarm] when it turns out to be switched off.
         * Never during a phone call (no screen, no notification popping up into it).
         */
        fun armOnFire(context: Context): Boolean {
            if (AlarmCalls.isCallActive(context)) {
                Log.i(LOG_TAG, "Alarm fired during a call: tone service not armed")
                return false
            }
            return arm(context).also { if (!it) Log.w(LOG_TAG, "Alarm tone service not armed on start") }
        }

        /** The alarm is skipped (off, phone call): remove the alarm notification. */
        fun disarm(context: Context) = send(context, intent(context, ACTION_DISARM))

        /** The station plays: "Snooze / Off", the service watches it for the first minutes. */
        fun playing(context: Context, snoozeMinutes: Int, stationName: String?) = send(
            context,
            intent(context, ACTION_PLAYING)
                .putExtra(EXTRA_SNOOZE_MINUTES, snoozeMinutes)
                .putExtra(EXTRA_STATION_NAME, stationName),
        )

        /** The station did not start: ring the system alarm tone. */
        fun ring(
            context: Context,
            snoozeMinutes: Int,
            cause: AlarmToneCause = AlarmToneCause.UNREACHABLE,
        ) = send(
            context,
            intent(context, ACTION_RING)
                .putExtra(EXTRA_SNOOZE_MINUTES, snoozeMinutes)
                .putExtra(EXTRA_TONE_CAUSE, cause.name),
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

/** The ringing fallback tone; a seam so tests can ring without a system tone. */
internal interface AlarmTone {
    val isPlaying: Boolean
    fun play()
    fun stop()
}

private class RingtoneTone(private val ringtone: Ringtone) : AlarmTone {
    override val isPlaying: Boolean get() = ringtone.isPlaying
    override fun play() = ringtone.play()
    override fun stop() = ringtone.stop()
}
