// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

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
import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.model.AlarmSchedule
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
 * Plays the chosen favorite (or the last station), optionally fading in. If no stream is
 * playing after [STREAM_WAIT_MS] (no network, Wi-Fi-only lock on mobile data, dead stream),
 * it falls back to the system alarm tone, so the alarm always wakes the user.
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
    private val notificationId: Int,
) {
    private var ringJob: Job? = null
    private var tone: Ringtone? = null
    private var wakeLock: PowerManager.WakeLock? = null

    fun isAlarmRequest(intent: Intent?): Boolean =
        intent?.action == PlaybackServiceIntents.ACTION_ALARM ||
            intent?.action == PlaybackServiceIntents.ACTION_ALARM_STOP

    fun handle(intent: Intent, startId: Int) {
        if (intent.action == PlaybackServiceIntents.ACTION_ALARM_STOP) {
            stop(startId)
            return
        }
        if (!widgetRequests.enterForeground()) {
            service.stopSelf(startId)
            return
        }
        ringJob?.cancel()
        acquireWakeLock()
        ringJob = scope.launch {
            try {
                ring(startId)
            } finally {
                // Playing: ExoPlayer's own wake lock (wake mode) has taken over.
                releaseWakeLock()
            }
        }
    }

    /** Keeps the CPU awake from the alarm until the stream (or the tone) runs; the device may
     *  otherwise doze off again while the station connects. */
    private fun acquireWakeLock() {
        releaseWakeLock()
        wakeLock = service.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RadioWave:alarm")
            ?.apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    fun release() {
        ringJob?.cancel()
        stopTone()
        releaseWakeLock()
    }

    private suspend fun ring(startId: Int) {
        val settings = settingsRepository.data.first()
        // Register the next occurrence first; a one-time alarm switches itself off.
        if (AlarmSchedule.isRepeating(settings.alarmDays)) {
            AlarmScheduler.update(service, settings)
        } else {
            settingsRepository.setAlarmEnabled(false)
        }
        if (!settings.alarmEnabled) {
            // Stale alarm (switched off meanwhile): leave quietly.
            Log.i(LOG_TAG, "Alarm fired while disabled, ignoring")
            leaveForeground(startId)
            return
        }
        ensureAudible()
        val station = settings.alarmStationUuid
            ?.let { uuid -> favoriteRepository.getFavorites().first().firstOrNull { it.uuid == uuid } }
            ?: lastStation()
        val playing = station != null && startStream(station, settings.alarmRampUp)
        if (playing) {
            if (settings.alarmRampUp) fadeIn()
            return
        }
        Log.w(LOG_TAG, "Alarm stream did not start (station=${station?.name}), using fallback tone")
        // Pause, not stop(): stop() would also stop this service and with it the tone.
        // Cancels the stream retries, so the stream can't kick in over the alarm tone.
        runCatching { playerController.pauseForExternalPlayback() }
        playFallbackTone()
    }

    private suspend fun startStream(station: Station, rampUp: Boolean): Boolean {
        try {
            radioPlayerManager.playStation(station)
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Alarm playStation failed", e)
            return false
        }
        if (rampUp) playerController.sessionPlayer()?.volume = FADE_START_VOLUME
        return withTimeoutOrNull(STREAM_WAIT_MS) {
            playerController.playerState.first { it.isPlaying }
        } != null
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

    /** A muted phone would make the alarm silent: lift the media volume to a minimum. */
    private fun ensureAudible() {
        val audio = service.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val min = (max * MIN_MEDIA_VOLUME_FRACTION).toInt().coerceAtLeast(1)
            if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) < min) {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, min, 0)
            }
        }.onFailure { Log.w(LOG_TAG, "Could not raise media volume", it) }
    }

    private suspend fun playFallbackTone() {
        val uri = RingtoneManager.getActualDefaultRingtoneUri(service, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val ringtone = uri?.let { RingtoneManager.getRingtone(service, it) }
        if (ringtone == null) {
            Log.w(LOG_TAG, "No alarm tone available")
            return
        }
        ringtone.audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) ringtone.isLooping = true
        tone = ringtone
        showAlarmNotification()
        ringtone.play()
        val until = System.currentTimeMillis() + FALLBACK_TONE_MS
        while (System.currentTimeMillis() < until && tone === ringtone) {
            delay(TONE_CHECK_MS)
            // Android 8.x has no looping ringtone: restart it.
            if (tone === ringtone && !ringtone.isPlaying) ringtone.play()
        }
        if (tone === ringtone) {
            stopTone()
            leaveForeground(null)
        }
    }

    private fun stop(startId: Int) {
        ringJob?.cancel()
        val hadTone = tone != null
        stopTone()
        if (hadTone) leaveForeground(startId) else service.stopSelf(startId)
    }

    private fun stopTone() {
        tone?.stop()
        tone = null
    }

    private fun leaveForeground(startId: Int?) {
        ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (startId != null) service.stopSelf(startId) else service.stopSelf()
    }

    private fun showAlarmNotification() {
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
        val notification = NotificationCompat.Builder(service, ALARM_CHANNEL_ID)
            .setSmallIcon(androidx.media3.session.R.drawable.media3_notification_small_icon)
            .setContentTitle(service.getString(R.string.alarm_notification_title))
            .setContentText(service.getString(R.string.alarm_notification_fallback))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setDeleteIntent(stopIntent)
            .addAction(0, service.getString(R.string.alarm_notification_stop), stopIntent)
            .build()
        try {
            ServiceCompat.startForeground(
                service,
                notificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } catch (e: RuntimeException) {
            // The tone still plays; only the stop button is missing.
            Log.w(LOG_TAG, "Could not show alarm notification in foreground", e)
        }
    }

    private companion object {
        const val LOG_TAG = "RadioWaveAlarm"
        const val ALARM_CHANNEL_ID = "radiowave_alarm"
        const val STOP_REQUEST_CODE = 0x4A1B
        const val STREAM_WAIT_MS = 30_000L
        const val FADE_START_VOLUME = 0.1f
        const val FADE_DURATION_MS = 30_000L
        const val FADE_STEP_MS = 1_000L
        const val MIN_MEDIA_VOLUME_FRACTION = 0.25f
        const val FALLBACK_TONE_MS = 5 * 60_000L
        const val TONE_CHECK_MS = 1_000L
        /** Stream wait + fade-in + tone, with headroom. */
        const val WAKE_LOCK_TIMEOUT_MS = 7 * 60_000L
    }
}
