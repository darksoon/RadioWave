// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.os.SystemClock
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.coordination.PlaybackSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manager class that serves as interface between UI and Player Service.
 */
@Singleton
class RadioPlayerManager @Inject constructor(
    private val playerController: PlayerController,
    private val streamQualityResolver: StreamQualityResolver,
    private val playbackCoordinator: PlaybackCoordinator,
) {
    val playerState: StateFlow<PlayerState> = playerController.playerState

    // Lives for the process's lifetime (this class is a Hilt @Singleton), same lifecycle as
    // playback itself — unlike a sleep timer implemented as Activity/Compose state, this
    // survives the hosting Activity being finished (e.g. swiped away from Recents) while the
    // foreground playback service keeps running, which is exactly when a sleep timer matters.
    private val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sleepTimerJob: Job? = null
    private var externalPlaybackStopper: (() -> Unit)? = null

    private val _sleepTimerEndsAtElapsedMs = MutableStateFlow<Long?>(null)
    val sleepTimerEndsAtElapsedMs: StateFlow<Long?> = _sleepTimerEndsAtElapsedMs.asStateFlow()

    /** Pass `null` to cancel an active timer. */
    fun setSleepTimer(minutes: Int?) {
        if (minutes == null || minutes <= 0) {
            sleepTimerJob?.cancel()
            _sleepTimerEndsAtElapsedMs.value = null
            return
        }
        startSleepTimer(SystemClock.elapsedRealtime() + minutes * 60_000L)
    }

    private fun startSleepTimer(endsAt: Long) {
        sleepTimerJob?.cancel()
        _sleepTimerEndsAtElapsedMs.value = endsAt
        sleepTimerJob = managerScope.launch {
            var fadeStarted = false
            try {
                val fadeAt = endsAt - SLEEP_FADE_MS
                delay((fadeAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                fadeStarted = true
                fadeOutUntil(endsAt)
                fadeStarted = false
                stop()
            } finally {
                // Cancelled or extended during the fade: back to the user's volume.
                if (fadeStarted) restoreVolumeAfterFade()
            }
        }
    }

    /**
     * Lowers the player volume to silence until [endsAt], so falling asleep isn't ended by a
     * hard cut. Leaves the volume alone when the user muted or something else (navigation
     * duck, audio focus) changed it meanwhile.
     */
    private suspend fun fadeOutUntil(endsAt: Long) {
        val steps = ((endsAt - SystemClock.elapsedRealtime()).coerceIn(0L, SLEEP_FADE_MS) / SLEEP_FADE_STEP_MS).toInt()
        val player = playerController.sessionPlayer()
        val startVolume = player?.volume ?: 0f
        // Fixed steps (not re-reading the clock): the timer then ends exactly at endsAt.
        var expected = startVolume
        var fading = player != null && startVolume > 0f && !playerController.playerState.value.isMuted
        for (step in 1..steps) {
            delay(SLEEP_FADE_STEP_MS)
            if (!fading || player == null) continue
            if (player.volume != expected) {
                fading = false
                continue
            }
            expected = startVolume * (1f - step.toFloat() / steps)
            player.volume = expected
        }
    }

    private fun restoreVolumeAfterFade() {
        if (playerController.playerState.value.isMuted) return
        playerController.sessionPlayer()?.volume = 1f
    }

    /** Moves the end of the active timer [minutes] later; starts one when none runs. */
    fun extendSleepTimer(minutes: Int) {
        val endsAt = _sleepTimerEndsAtElapsedMs.value
        if (endsAt == null) {
            setSleepTimer(minutes)
            return
        }
        val base = maxOf(endsAt, SystemClock.elapsedRealtime())
        startSleepTimer(base + minutes * 60_000L)
    }

    suspend fun playStation(
        station: Station,
        automotiveMode: Boolean = false,
    ) {
        val selectedStation = streamQualityResolver.resolve(
            station = station,
            automotiveMode = automotiveMode,
        )
        playerController.playStation(selectedStation)
    }

    fun playPreviousStation() {
        playerController.playPreviousStation()
    }

    fun playNextStation() {
        playerController.playNextStation()
    }


    /**
     * Stops the radio. By default (sleep timer) any other player, e.g. a podcast, is paused
     * too; dismissing the radio mini player passes false and leaves a podcast alone.
     */
    fun stop(pauseOtherPlayers: Boolean = true) {
        setSleepTimer(null)
        if (pauseOtherPlayers) playbackCoordinator.pauseAll(except = PlaybackSource.RADIO)
        try {
            externalPlaybackStopper?.invoke()
        } finally {
            playerController.stop()
        }
    }

    /** The active remote output registers its stop command without a Cast dependency here. */
    fun setExternalPlaybackStopper(stopper: (() -> Unit)?) {
        externalPlaybackStopper = stopper
    }

    fun togglePlayPause() {
        playerController.togglePlayPause()
    }

    fun pauseForExternalPlayback() {
        playerController.pauseForExternalPlayback()
    }

    fun toggleMute() {
        playerController.toggleMute()
    }

    fun release() {
        managerScope.cancel()
        playerController.release()
    }

    private companion object {
        /** Fade-out at the end of the sleep timer. */
        const val SLEEP_FADE_MS = 60_000L
        const val SLEEP_FADE_STEP_MS = 500L
    }
}
