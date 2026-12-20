// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.os.SystemClock
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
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
        sleepTimerJob?.cancel()
        if (minutes == null || minutes <= 0) {
            _sleepTimerEndsAtElapsedMs.value = null
            return
        }
        val endsAt = SystemClock.elapsedRealtime() + minutes * 60_000L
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
        val player = playerController.sessionPlayer() ?: return
        if (playerController.playerState.value.isMuted) return
        val startVolume = player.volume
        if (startVolume <= 0f) return
        var expected = startVolume
        while (true) {
            val remaining = endsAt - SystemClock.elapsedRealtime()
            if (remaining <= 0L) break
            if (player.volume != expected) return
            expected = startVolume * (remaining.toFloat() / SLEEP_FADE_MS).coerceIn(0f, 1f)
            player.volume = expected
            delay(minOf(SLEEP_FADE_STEP_MS, remaining))
        }
    }

    private fun restoreVolumeAfterFade() {
        if (playerController.playerState.value.isMuted) return
        playerController.sessionPlayer()?.volume = 1f
    }

    /** Remaining minutes of the active timer plus [minutes]; starts one when none runs. */
    fun extendSleepTimer(minutes: Int) {
        val endsAt = _sleepTimerEndsAtElapsedMs.value
        val remainingMin = endsAt?.let { ((it - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + 59_999L) / 60_000L } ?: 0L
        setSleepTimer((remainingMin + minutes).toInt())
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


    fun stop() {
        setSleepTimer(null)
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
