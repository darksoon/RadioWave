// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.app.Service
import android.content.Intent
import android.media.AudioManager
import android.os.PowerManager
import android.util.Log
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
 * within [STREAM_WAIT_MS] (no network, Wi-Fi-only lock on mobile data, dead stream) the
 * separate [AlarmToneService] rings the system alarm tone, so the alarm always wakes the user.
 * Either way that service then offers "Snooze / Off" in its own notification. A snoozed alarm
 * comes back as [PlaybackServiceIntents.EXTRA_SNOOZE]: it rings like the regular one but
 * leaves the regular schedule alone.
 * This service itself only keeps the usual media foreground state (as for a widget tap).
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
) {
    private var ringJob: Job? = null

    fun isAlarmRequest(intent: Intent?): Boolean =
        intent?.action == PlaybackServiceIntents.ACTION_ALARM

    fun handle(intent: Intent, startId: Int) {
        val snooze = intent.getBooleanExtra(PlaybackServiceIntents.EXTRA_SNOOZE, false)
        // A snooze rings once: it is used up now (also clears its stored time).
        if (snooze) AlarmScheduler.cancelSnooze(service)
        // startForegroundService() obligation of this service: the media notification, as for
        // a widget tap.
        if (!widgetRequests.enterForeground()) {
            service.stopSelf(startId)
            return
        }
        val state = playerController.playerState.value
        // Any sleep timer (also "until the end of the track/episode") means: fell asleep.
        val asleepWithRadio = radioPlayerManager.sleepTimerMode.value != null
        if (state.isActive() && !asleepWithRadio) {
            // Radio already playing without a sleep timer: the user is awake (or listening).
            // Only plan the next alarm.
            if (snooze) {
                AlarmToneService.clearSnoozeNotice(service)
                AlarmVolumeStore.clear(service)
            }
            ringJob?.cancel()
            ringJob = scope.launch {
                if (!snooze) planNext(settingsRepository.data.first())
                service.stopSelf(startId)
            }
            return
        }
        // Arm the tone service now, while the alarm's foreground-start exemption holds.
        val armed = AlarmToneService.arm(service)
        ringJob?.cancel()
        ringJob = scope.launch {
            // Local, so a newer alarm can't release this job's lock (or the other way round).
            val wakeLock = acquireWakeLock()
            try {
                ring(startId, armed, snooze)
            } finally {
                // Playing: ExoPlayer's own wake lock (wake mode) has taken over.
                wakeLock?.takeIf { it.isHeld }?.release()
            }
        }
    }

    fun release() {
        ringJob?.cancel()
    }

    private suspend fun planNext(settings: AppSettingsState) {
        // Register the next occurrence; a one-time alarm switches itself off.
        if (AlarmSchedule.isRepeating(settings.alarmDays)) {
            AlarmScheduler.update(service, settings)
        } else if (settings.alarmEnabled) {
            settingsRepository.setAlarmEnabled(false)
        }
    }

    private suspend fun ring(startId: Int, toneArmed: Boolean, snooze: Boolean) {
        val settings = settingsRepository.data.first()
        // A snooze leaves the regular plan alone and rings even after a one-time alarm
        // switched itself off.
        if (!snooze) planNext(settings)
        if (!snooze && !settings.alarmEnabled) {
            Log.i(LOG_TAG, "Alarm fired while disabled, ignoring")
            AlarmToneService.disarm(service)
            leave(startId)
            return
        }
        if (isCallActive()) {
            // Never ring into a phone call.
            Log.i(LOG_TAG, "Alarm skipped: call active")
            // A skipped snooze ends that alarm; nothing will offer "Off" for its volume.
            if (snooze) AlarmVolumeStore.clear(service)
            AlarmToneService.disarm(service)
            leave(startId)
            return
        }
        // A sleep timer (of any kind) would stop (or fade out) the alarm stream later; the
        // volume writes of its fade-out and our fade-in would also fight each other.
        radioPlayerManager.setSleepTimer(null)
        // Muted from last night: an alarm must be audible.
        if (playerController.playerState.value.isMuted) playerController.toggleMute()
        ensureAudible(settings.alarmVolumePercent)

        val current = playerController.playerState.value
        val playing = if (current.isActive()) {
            // Fell asleep with the radio (sleep timer): keep the station, just wake up.
            playerController.sessionPlayer()?.volume = 1f
            true
        } else {
            val station = settings.alarmStationUuid
                ?.let { uuid -> favoriteRepository.getFavorites().first().firstOrNull { it.uuid == uuid } }
                ?: lastStation()
            station != null && startStream(station, settings.alarmRampUp)
        }
        if (playing) {
            AlarmToneService.playing(
                service,
                settings.alarmSnoozeMinutes,
                playerController.playerState.value.currentStation?.name,
            )
            if (settings.alarmRampUp && !current.isActive()) fadeIn()
            return
        }
        Log.w(LOG_TAG, "Alarm stream did not start, ringing the fallback tone")
        // Stop the stream attempt (retries, failover) so it can't start over the tone.
        runCatching { playerController.pauseForExternalPlayback() }
        if (toneArmed) AlarmToneService.ring(service, settings.alarmSnoozeMinutes)
        leave(startId)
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

    /**
     * Media volume to the alarm's own level (restored on "Off", see [AlarmVolumeStore]); the
     * alarm stream (fallback tone) only up to a minimum, so a muted phone still rings.
     */
    private fun ensureAudible(volumePercent: Int) {
        AlarmVolumeStore.apply(service, volumePercent)
        val audio = service.getSystemService(AudioManager::class.java) ?: return
        val stream = AudioManager.STREAM_ALARM
        runCatching {
            val max = audio.getStreamMaxVolume(stream)
            val min = (max * MIN_VOLUME_FRACTION).toInt().coerceAtLeast(1)
            if (audio.getStreamVolume(stream) < min) audio.setStreamVolume(stream, min, 0)
        }.onFailure { Log.w(LOG_TAG, "Could not raise the alarm volume", it) }
    }

    /**
     * Ends this service's part, like a widget request that didn't play: something still
     * playing keeps the media foreground; otherwise leave the foreground (detach a paused
     * session's notification, remove our placeholder) and stop.
     */
    private fun leave(startId: Int) {
        val state = playerController.playerState.value
        if (state.isActive() || playerController.sessionPlayer()?.playWhenReady == true) return
        val stopMode = if (state.currentStation != null && state.error == null) {
            ServiceCompat.STOP_FOREGROUND_DETACH
        } else {
            ServiceCompat.STOP_FOREGROUND_REMOVE
        }
        ServiceCompat.stopForeground(service, stopMode)
        service.stopSelf(startId)
    }

    private fun acquireWakeLock(): PowerManager.WakeLock? =
        service.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RadioWave:alarm")
            ?.apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }

    private fun PlayerState.isActive(): Boolean = isPlaying || isLoading || isBuffering

    private companion object {
        const val LOG_TAG = "RadioWaveAlarm"
        const val STREAM_WAIT_MS = 30_000L
        const val FADE_START_VOLUME = 0.1f
        const val FADE_DURATION_MS = 30_000L
        const val FADE_STEP_MS = 1_000L
        const val MIN_VOLUME_FRACTION = 0.25f
        /** Stream wait + fade-in, with headroom. */
        const val WAKE_LOCK_TIMEOUT_MS = 2 * 60_000L
    }
}
