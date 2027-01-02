// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.app.Service
import android.content.Intent
import android.media.AudioManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import de.darksoon.radiowave.core.data.crash.CrashRecorder
import de.darksoon.radiowave.core.data.crash.CrashStep
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.model.AlarmSchedule
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.AlarmScheduler
import de.darksoon.radiowave.core.player.AlarmSound
import de.darksoon.radiowave.core.player.AlarmSpeakerRoute
import de.darksoon.radiowave.core.player.AlarmVolumeStore
import de.darksoon.radiowave.core.player.MissedAlarms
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
    private val isAutomotiveSession: () -> Boolean,
) {
    private var ringJob: Job? = null

    /** The alarm is starting its station (or fading in); it still decides about the foreground state. */
    val isActive: Boolean get() = ringJob?.isActive == true
    private var playingWatch: Job? = null
    // Newest ring(): an older, cancelled one must not end the alarm of a newer one.
    private var ringCount = 0

    fun isAlarmRequest(intent: Intent?): Boolean =
        intent?.action == PlaybackServiceIntents.ACTION_ALARM

    fun handle(intent: Intent, startId: Int) {
        CrashRecorder.step(CrashStep.ALARM_FIRED)
        val snooze = intent.getBooleanExtra(PlaybackServiceIntents.EXTRA_SNOOZE, false)
        // A snooze rings once: it is used up now (time and "Snoozing until …" notification).
        if (snooze) AlarmScheduler.consumeSnooze(service)
        // startForegroundService() obligation of this service: the media notification, as for
        // a widget tap.
        if (!widgetRequests.enterForeground()) {
            service.stopSelf(startId)
            return
        }
        // Only now counts as rung: without the foreground the alarm can't do anything.
        if (!snooze) MissedAlarms.recordFired(service)
        val state = playerController.playerState.value
        // Any sleep timer (also "until the end of the track/episode") means: fell asleep.
        val asleepWithRadio = radioPlayerManager.sleepTimerMode.value != null
        if (AlarmWakeRules.isAlreadyListening(state, mediaVolume(), asleepWithRadio)) {
            // Radio audible without a sleep timer: the user is awake (or listening).
            // Only plan the next alarm.
            // The snoozed alarm ends here: give the volume back (unless changed meanwhile).
            if (snooze) AlarmVolumeStore.restore(service)
            ringJob?.cancel()
            ringJob = scope.launch {
                if (!snooze) planNext(settingsRepository.data.first())
                service.stopSelf(startId)
            }
            return
        }
        // A new alarm takes over notification 43 and the volume record: the watcher of an
        // earlier playing alarm must not end anything any more.
        stopPlayingWatch(endAlarm = false)
        AlarmNotices.endPlaying(service)
        // The tone service (fallback tone, "Snooze / Off", full-screen alarm) must start right
        // here, synchronously in the start command of the alarm: that is what the alarm-clock
        // exemption for foreground starts from the background covers. Started later from the
        // coroutine (after reading the settings, starting the stream) Android may refuse it,
        // and then there is neither notification nor full screen nor fallback tone. Only this
        // app's own alarm intents get here (token checked by the service); ring() disarms it
        // again at once when the alarm turns out to be switched off.
        val toneArmed = AlarmToneService.armOnFire(service)
        ringJob?.cancel()
        val run = ++ringCount
        ringJob = scope.launch {
            // Local, so a newer alarm can't release this job's lock (or the other way round).
            val wakeLock = acquireWakeLock()
            try {
                ring(startId, snooze, toneArmed)
            } finally {
                if (playingWatch == null && run == ringCount) radioPlayerManager.endAlarm()
                // Playing: ExoPlayer's own wake lock (wake mode) has taken over.
                wakeLock?.takeIf { it.isHeld }?.release()
            }
        }
    }

    fun release() {
        ringJob?.cancel()
        // The playback service goes away, so the alarm's station is gone: end its notification.
        stopPlayingWatch(endAlarm = true)
        radioPlayerManager.endAlarm()
    }

    private suspend fun planNext(settings: AppSettingsState) {
        // Register the next occurrence; a one-time alarm switches itself off.
        if (AlarmSchedule.isRepeating(settings.alarmDays)) {
            AlarmScheduler.update(service, settings)
        } else if (settings.alarmEnabled) {
            settingsRepository.setAlarmEnabled(false)
        }
    }

    private suspend fun ring(startId: Int, snooze: Boolean, armedOnStart: Boolean) {
        val settings = settingsRepository.data.first()
        // A snooze leaves the regular plan alone and rings even after a one-time alarm
        // switched itself off.
        if (!snooze) planNext(settings)
        if (!snooze && !settings.alarmEnabled) {
            Log.i(LOG_TAG, "Alarm fired while disabled, ignoring")
            if (armedOnStart) AlarmToneService.disarm(service)
            leave(startId)
            return
        }
        if (AlarmCalls.isCallActive(service)) {
            // Never ring into a phone call.
            Log.i(LOG_TAG, "Alarm skipped: call active")
            if (armedOnStart) AlarmToneService.disarm(service)
            // A snoozed alarm set the alarm volume last time: give it back.
            if (snooze) AlarmVolumeStore.restore(service)
            leave(startId)
            return
        }
        // Not armed on start (no stored plan, e.g. after an update): a late try, which
        // Android may refuse.
        val toneArmed = armedOnStart || AlarmToneService.arm(service)
        if (!toneArmed) Log.w(LOG_TAG, "Alarm tone service not armed: no fallback tone, no full-screen alarm")
        // Left casting last evening: the alarm rings here, not on the television.
        radioPlayerManager.beginAlarm()
        // A sleep timer (of any kind) would stop (or fade out) the alarm stream later; the
        // volume writes of its fade-out and our fade-in would also fight each other.
        radioPlayerManager.setSleepTimer(null)
        // Muted from last night: an alarm must be audible.
        if (playerController.playerState.value.isMuted) playerController.toggleMute()
        // Not in the car: its sound system plays media, and the car keeps the app allowed to.
        val speaker = settings.alarmSpeaker && !isAutomotiveSession()
        // Over the speaker with headphones connected: only the headphones' media volume could be
        // set, the speaker's own may be 0. The alarm volume counts for the speaker as well.
        val alarmSound = !isAutomotiveSession() &&
            (AlarmSound.isNeeded || (speaker && AlarmVolumeStore.isOnExternalOutput(service)))
        ensureAudible(settings.alarmVolumePercent, alarmSound)

        val current = playerController.playerState.value
        val keepsStation = AlarmWakeRules.canWakeWithRunningStation(current)
        var hasStation = true
        val playing = if (keepsStation) {
            // Fell asleep with the radio (sleep timer, muted): keep the station, just wake up.
            if (alarmSound) current.currentStation?.let { playerController.enterAlarmSound(it.uuid, force = true) }
            playerController.sessionPlayer()?.volume = 1f
            true
        } else {
            val station = settings.alarmStationUuid
                ?.let { uuid -> favoriteRepository.getFavorites().first().firstOrNull { it.uuid == uuid } }
                ?: lastStation()
            hasStation = station != null
            station != null && startStream(station, settings.alarmRampUp, speaker, alarmSound)
        }
        if (playing) {
            // Again after the start: the player may have been (re)created for the stream.
            route(speaker, alarmSound)
            AlarmToneService.playing(
                service,
                settings.alarmSnoozeMinutes,
                playerController.playerState.value.currentStation?.name,
            )
            watchPlaying(settings.alarmSnoozeMinutes) { route(speaker, alarmSound) }
            if (settings.alarmRampUp && !keepsStation) fadeIn()
            return
        }
        Log.w(LOG_TAG, "Alarm stream did not start, ringing the fallback tone")
        AlarmSpeakerRoute.release()
        val cause = AlarmToneCause.of(playerController.playerState.value.error, hasStation)
        // Stop the stream attempt (retries, failover) so it can't start over the tone.
        runCatching { playerController.pauseForExternalPlayback() }
        AlarmVolumeStore.raiseForTone(service, MIN_VOLUME_FRACTION)
        if (toneArmed) AlarmToneService.ring(service, settings.alarmSnoozeMinutes, cause)
        leave(startId)
    }

    private fun route(speaker: Boolean, alarmSound: Boolean) {
        val player = playerController.sessionPlayer()
        val uuid = playerController.playerState.value.currentStation?.uuid
        when {
            speaker -> AlarmSpeakerRoute.apply(service, player, uuid)
            alarmSound -> AlarmSpeakerRoute.followMedia(service, player, uuid)
        }
    }

    private suspend fun startStream(
        station: Station,
        rampUp: Boolean,
        speaker: Boolean,
        alarmSound: Boolean,
    ): Boolean {
        if (alarmSound) playerController.enterAlarmSound(station.uuid, force = true)
        try {
            radioPlayerManager.playStation(
                station,
                automotiveMode = isAutomotiveSession(),
                allowRewind = false,
            )
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Alarm playStation failed", e)
            return false
        }
        // Before the first audio, so nothing reaches the headphones first.
        route(speaker, alarmSound)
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
     * Watches the alarm's station while "Snooze / Off" is up ([AlarmNotices.PLAYING_NOTICE_MS]),
     * see [AlarmStreamWatch]: radio stopped by the user ends the alarm (volume back unless
     * changed), a stream that breaks off in the first minutes rings the fallback tone.
     */
    private fun watchPlaying(snoozeMinutes: Int, routeAgain: () -> Unit) {
        stopPlayingWatch(endAlarm = false)
        val job = scope.launch {
            val verdict = withTimeoutOrNull(AlarmNotices.PLAYING_NOTICE_MS) { watchStream(routeAgain) }
            playingWatch = null
            if (verdict == AlarmStreamWatch.Verdict.RING_TONE) ringAfterStreamLost(snoozeMinutes) else endPlayingAlarm()
        }
        playingWatch = job
    }

    private suspend fun watchStream(routeAgain: () -> Unit): AlarmStreamWatch.Verdict {
        var tracker = AlarmStreamWatch.Tracker(SystemClock.elapsedRealtime())
        val stationUuid = playerController.playerState.value.currentStation?.uuid
        // The tone service sets the mark a moment later, so its absence only counts afterwards.
        var wasMarked = false
        var wasInCall = false
        while (true) {
            // "Snooze" / "Off" / the swipe ended it: what the radio does now is no alarm any more.
            if (AlarmNotices.isPlaying(service)) {
                wasMarked = true
            } else if (wasMarked) {
                return AlarmStreamWatch.Verdict.END_ALARM
            }
            if (AlarmCalls.isCallActive(service)) {
                // The radio is only held for the call and goes on afterwards, still as the alarm.
                tracker = AlarmStreamWatch.Tracker(SystemClock.elapsedRealtime())
                wasInCall = true
                delay(AlarmStreamWatch.POLL_MS)
                continue
            }
            val state = playerController.playerState.value
            // Another station was picked: awake.
            if (state.currentStation != null && state.currentStation?.uuid != stationUuid) {
                return AlarmStreamWatch.Verdict.END_ALARM
            }
            if (wasInCall && state.isPlaying) {
                // The pause for the call gave the speaker back.
                wasInCall = false
                routeAgain()
            }
            val health = AlarmStreamWatch.health(state.isPlaying, state.isLoading, state.isBuffering, state.error != null)
            val verdict = tracker.update(health, SystemClock.elapsedRealtime())
            if (verdict != AlarmStreamWatch.Verdict.CONTINUE) return verdict
            delay(AlarmStreamWatch.POLL_MS)
        }
    }

    private fun ringAfterStreamLost(snoozeMinutes: Int) {
        Log.w(LOG_TAG, "Alarm stream lost, ringing the fallback tone")
        // Stop the reconnect attempts so the radio can't start over the tone.
        runCatching { playerController.pauseForExternalPlayback() }
        radioPlayerManager.endAlarm()
        AlarmVolumeStore.raiseForTone(service, MIN_VOLUME_FRACTION)
        AlarmSpeakerRoute.release()
        AlarmToneService.ring(service, snoozeMinutes, AlarmToneCause.UNREACHABLE)
    }

    /** [endAlarm]: the alarm is over (service ends); false: a newer alarm takes over. */
    private fun stopPlayingWatch(endAlarm: Boolean) {
        val job = playingWatch ?: return
        playingWatch = null
        job.cancel()
        if (endAlarm) endPlayingAlarm()
    }

    private fun endPlayingAlarm() {
        // No-op when "Snooze"/"Off"/the swipe already ended it.
        AlarmActionReceiver.playing(service, AlarmCommand.TIMEOUT, stopRadio = {})
        radioPlayerManager.endAlarm()
    }

    /** Volume step the radio plays at, 1 when it can't be read (then only the player state decides). */
    private fun mediaVolume(): Int = runCatching {
        // A station still playing from the last alarm is an alarm sound.
        val stream = if (AlarmSound.inUse) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
        service.getSystemService(AudioManager::class.java)?.getStreamVolume(stream)
    }.getOrNull() ?: 1

    /**
     * Volume to the alarm's own level (restored on "Off", see [AlarmVolumeStore]). Where the
     * station is a media sound, the alarm volume (fallback tone) goes up to a minimum as well,
     * so a muted phone still rings.
     */
    private fun ensureAudible(volumePercent: Int, alarmSound: Boolean) {
        if (alarmSound) {
            AlarmVolumeStore.apply(service, volumePercent, AudioManager.STREAM_ALARM)
            return
        }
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
