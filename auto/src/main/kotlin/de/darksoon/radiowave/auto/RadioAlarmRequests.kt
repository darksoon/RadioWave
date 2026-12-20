// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.model.AlarmSchedule
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.AlarmScheduler
import de.darksoon.radiowave.core.player.PlaybackServiceIntents
import de.darksoon.radiowave.core.player.PlayerController
import de.darksoon.radiowave.core.player.RadioPlayerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The radio alarm firing inside the playback service.
 *
 * Plays the chosen favorite (or the last station), optionally fading in. If no stream plays
 * within [STREAM_WAIT_MS] (no network, Wi-Fi-only lock on mobile data, dead stream) it falls
 * back to the system alarm tone, so the alarm always wakes the user.
 *
 * The alarm uses its own notification id ([alarmNotificationId]), never the Media3 media
 * notification id: Media3 re-posts and removes that one on every player event, which would
 * otherwise take away the stop button (and the foreground state) while the tone rings.
 */
internal class RadioAlarmRequests(
    private val service: Service,
    private val scope: CoroutineScope,
    private val widgetRequests: WidgetPlaybackRequests,
    private val radioPlayerManager: RadioPlayerManager,
    private val playerController: PlayerController,
    private val favoriteRepository: FavoriteRepository,
    private val settingsRepository: SettingsRepository,
    private val lastStation: () -> Station?,
    private val isCallActive: () -> Boolean,
    private val isAutomotiveSession: () -> Boolean,
    private val alarmNotificationId: Int,
) {
    private var ringJob: Job? = null
    private var tone: Ringtone? = null

    fun isAlarmRequest(intent: Intent?): Boolean =
        intent?.action == PlaybackServiceIntents.ACTION_ALARM ||
            intent?.action == PlaybackServiceIntents.ACTION_ALARM_STOP

    fun handle(intent: Intent, startId: Int) {
        if (intent.action == PlaybackServiceIntents.ACTION_ALARM_STOP) {
            stop(startId)
            return
        }
        // Radio already playing: the user is awake (or listening). Keep the current
        // foreground (media notification) and only plan the next alarm.
        if (playerController.playerState.value.isActive()) {
            widgetRequests.enterForeground()
            ringJob?.cancel()
            ringJob = scope.launch {
                planNext(settingsRepository.data.first())
                service.stopSelf(startId)
            }
            return
        }
        val starting = alarmNotification(service.getString(R.string.alarm_notification_starting), withStop = false)
        if (!enterAlarmForeground(starting)) {
            service.stopSelf(startId)
            return
        }
        ringJob?.cancel()
        stopTone()
        ringJob = scope.launch {
            // Local, so a newer alarm can't release this job's lock (or the other way round).
            val wakeLock = acquireWakeLock()
            try {
                ring(startId)
            } finally {
                // Playing: ExoPlayer's own wake lock (wake mode) has taken over.
                wakeLock?.takeIf { it.isHeld }?.release()
            }
        }
    }

    fun release() {
        ringJob?.cancel()
        stopTone()
    }

    private suspend fun planNext(settings: AppSettingsState) {
        // Register the next occurrence; a one-time alarm switches itself off.
        if (AlarmSchedule.isRepeating(settings.alarmDays)) {
            AlarmScheduler.update(service, settings)
        } else if (settings.alarmEnabled) {
            settingsRepository.setAlarmEnabled(false)
        }
    }

    private suspend fun ring(startId: Int) {
        val settings = settingsRepository.data.first()
        planNext(settings)
        if (!settings.alarmEnabled) {
            Log.i(LOG_TAG, "Alarm fired while disabled, ignoring")
            leave(startId)
            return
        }
        if (isCallActive()) {
            // Never ring into a phone call.
            Log.i(LOG_TAG, "Alarm skipped: call active")
            leave(startId)
            return
        }
        ensureAudible()
        val station = settings.alarmStationUuid
            ?.let { uuid -> favoriteRepository.getFavorites().first().firstOrNull { it.uuid == uuid } }
            ?: lastStation()
        val playing = station != null && startStream(station, settings.alarmRampUp)
        if (playing) {
            // Media3 shows its media notification now; ours is no longer needed.
            delay(NOTIFICATION_HANDOVER_MS)
            service.getSystemService(NotificationManager::class.java)?.cancel(alarmNotificationId)
            if (settings.alarmRampUp) fadeIn()
            return
        }
        Log.w(LOG_TAG, "Alarm stream did not start (station=${station?.name}), using fallback tone")
        // Pause, not stop(): stop() would also stop this service and with it the tone.
        // Cancels the stream retries, so the stream can't kick in over the alarm tone.
        runCatching { playerController.pauseForExternalPlayback() }
        playFallbackTone(startId)
    }

    private suspend fun startStream(station: Station, rampUp: Boolean): Boolean {
        try {
            radioPlayerManager.playStation(station, automotiveMode = isAutomotiveSession())
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Alarm playStation failed", e)
            return false
        }
        if (rampUp) playerController.sessionPlayer()?.volume = FADE_START_VOLUME
        // Ends early on an error (focus refused, Wi-Fi-only lock, no station) instead of
        // waiting the full time; only this station counts as "playing".
        val result = withTimeoutOrNull(STREAM_WAIT_MS) {
            playerController.playerState.first { state ->
                (state.isPlaying && state.currentStation?.uuid == station.uuid) ||
                    state.error != null ||
                    state.currentStation == null
            }
        }
        return result != null && result.isPlaying && result.error == null
    }

    /** Raise the player volume to full; stops when someone else changes it (mute, duck). */
    private suspend fun fadeIn() {
        val player = playerController.sessionPlayer() ?: return
        var volume = FADE_START_VOLUME
        player.volume = volume
        val steps = (FADE_DURATION_MS / FADE_STEP_MS).toInt()
        repeat(steps) { step ->
            delay(FADE_STEP_MS)
            if (player.volume != volume || playerController.playerState.value.isMuted) return
            volume = FADE_START_VOLUME + (1f - FADE_START_VOLUME) * (step + 1) / steps
            player.volume = volume.coerceAtMost(1f)
        }
        player.volume = 1f
    }

    /** A muted phone would make the alarm silent: lift media and alarm volume to a minimum. */
    private fun ensureAudible() {
        val audio = service.getSystemService(AudioManager::class.java) ?: return
        for (stream in intArrayOf(AudioManager.STREAM_MUSIC, AudioManager.STREAM_ALARM)) {
            runCatching {
                val max = audio.getStreamMaxVolume(stream)
                val min = (max * MIN_VOLUME_FRACTION).toInt().coerceAtLeast(1)
                if (audio.getStreamVolume(stream) < min) audio.setStreamVolume(stream, min, 0)
            }.onFailure { Log.w(LOG_TAG, "Could not raise volume of stream $stream", it) }
        }
    }

    private suspend fun playFallbackTone(startId: Int) {
        val uri = RingtoneManager.getActualDefaultRingtoneUri(service, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val ringtone = uri?.let { RingtoneManager.getRingtone(service, it) }
        if (ringtone == null) {
            Log.w(LOG_TAG, "No alarm tone available")
            leave(startId)
            return
        }
        ringtone.audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) ringtone.isLooping = true
        tone = ringtone
        // Still foreground with our own id since handle(); this only swaps in the stop button.
        enterAlarmForeground(alarmNotification(service.getString(R.string.alarm_notification_fallback), withStop = true))
        ringtone.play()
        try {
            val until = System.currentTimeMillis() + FALLBACK_TONE_MS
            while (System.currentTimeMillis() < until && tone === ringtone) {
                delay(TONE_CHECK_MS)
                // Android 8.x has no looping ringtone: restart it.
                if (tone === ringtone && !ringtone.isPlaying) ringtone.play()
            }
        } finally {
            // Also when cancelled by a newer alarm: never leave this tone ringing.
            ringtone.stop()
            if (tone === ringtone) tone = null
        }
        leave(startId)
    }

    private fun stop(startId: Int) {
        ringJob?.cancel()
        stopTone()
        leave(startId)
    }

    private fun stopTone() {
        tone?.stop()
        tone = null
    }

    /**
     * Ends the alarm. Something still playing (the user started the radio meanwhile) keeps
     * the service in the foreground; otherwise our notification goes and the service stops.
     */
    private fun leave(startId: Int) {
        service.getSystemService(NotificationManager::class.java)?.cancel(alarmNotificationId)
        val stillPlaying = playerController.playerState.value.isActive() ||
            playerController.sessionPlayer()?.playWhenReady == true
        if (stillPlaying) {
            widgetRequests.enterForeground()
        } else {
            ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        service.stopSelf(startId)
    }

    private fun enterAlarmForeground(notification: Notification): Boolean = try {
        ServiceCompat.startForeground(
            service,
            alarmNotificationId,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
        true
    } catch (e: RuntimeException) {
        Log.w(LOG_TAG, "Could not enter foreground for the alarm", e)
        false
    }

    private fun acquireWakeLock(): PowerManager.WakeLock? =
        service.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RadioWave:alarm")
            ?.apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }

    private fun alarmNotification(text: String, withStop: Boolean): Notification {
        NotificationManagerCompat.from(service).createNotificationChannel(
            NotificationChannelCompat.Builder(ALARM_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName(service.getString(R.string.alarm_channel_name))
                .setSound(null, null)
                .build(),
        )
        val stopIntent = PendingIntent.getService(
            service,
            STOP_REQUEST_CODE,
            PlaybackServiceIntents.alarmStop(service),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(service, ALARM_CHANNEL_ID)
            .setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon)
            .setContentTitle(service.getString(R.string.alarm_notification_title))
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (withStop) {
            builder.setDeleteIntent(stopIntent)
            builder.addAction(0, service.getString(R.string.alarm_notification_stop), stopIntent)
        }
        return builder.build()
    }

    private fun PlayerState.isActive(): Boolean = isPlaying || isLoading || isBuffering

    private companion object {
        const val LOG_TAG = "RadioWaveAlarm"
        const val ALARM_CHANNEL_ID = "radiowave_alarm"
        const val STOP_REQUEST_CODE = 0x4A1B
        const val STREAM_WAIT_MS = 30_000L
        const val NOTIFICATION_HANDOVER_MS = 1_500L
        const val FADE_START_VOLUME = 0.1f
        const val FADE_DURATION_MS = 30_000L
        const val FADE_STEP_MS = 1_000L
        const val MIN_VOLUME_FRACTION = 0.25f
        const val FALLBACK_TONE_MS = 5 * 60_000L
        const val TONE_CHECK_MS = 1_000L
        /** Stream wait + fade-in + tone, with headroom. */
        const val WAKE_LOCK_TIMEOUT_MS = 7 * 60_000L
    }
}
