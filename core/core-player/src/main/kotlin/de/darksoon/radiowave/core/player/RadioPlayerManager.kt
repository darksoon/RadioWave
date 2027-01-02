// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.os.SystemClock
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.RewindState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.TitleStabilizer
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.coordination.PlaybackSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** What ends the active sleep timer. */
enum class SleepTimerMode {
    /** A fixed time ([RadioPlayerManager.sleepTimerEndsAtElapsedMs]). */
    DURATION,

    /** The next ICY title change of the radio, at the latest after a safety cap. */
    END_OF_TRACK,

    /** The end of the podcast episode that is playing (no deadline). */
    END_OF_EPISODE,
}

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

    /** Number of the newest start or stop; see [playStation]. */
    private var latestRequest = 0

    /**
     * When the timer stops playback at the latest; null without a timer and for
     * [SleepTimerMode.END_OF_EPISODE]. For [SleepTimerMode.END_OF_TRACK] it is the safety cap.
     */
    private val _sleepTimerEndsAtElapsedMs = MutableStateFlow<Long?>(null)
    val sleepTimerEndsAtElapsedMs: StateFlow<Long?> = _sleepTimerEndsAtElapsedMs.asStateFlow()

    /** Kind of the active sleep timer; null when none runs. */
    private val _sleepTimerMode = MutableStateFlow<SleepTimerMode?>(null)
    val sleepTimerMode: StateFlow<SleepTimerMode?> = _sleepTimerMode.asStateFlow()

    init {
        playbackCoordinator.setEpisodeListener(::onEpisodeEvent)
    }

    /** Pass `null` to cancel an active timer (of any mode). */
    fun setSleepTimer(minutes: Int?) {
        if (minutes == null || minutes <= 0) {
            sleepTimerJob?.cancel()
            sleepTimerJob = null
            _sleepTimerEndsAtElapsedMs.value = null
            _sleepTimerMode.value = null
            return
        }
        startSleepTimer(SystemClock.elapsedRealtime() + minutes * 60_000L)
    }

    /**
     * Stops the radio at the next ICY title change, with a short fade-out. Stations whose
     * title never changes (or that stop sending it) are stopped normally after
     * [TRACK_END_CAP_MS]. Returns false (and changes nothing) when the station sends no title.
     *
     * Radio only: the timer ends at once when the radio is stopped, and at its end it never
     * pauses another player (a podcast started meanwhile keeps playing).
     */
    fun setSleepTimerUntilTrackEnd(): Boolean {
        val state = playerState.value
        val title = trackKey(state) ?: return false
        sleepTimerJob?.cancel()
        val endsAt = SystemClock.elapsedRealtime() + TRACK_END_CAP_MS
        _sleepTimerEndsAtElapsedMs.value = endsAt
        _sleepTimerMode.value = SleepTimerMode.END_OF_TRACK
        val detector = TrackChangeDetector(
            stationUuid = state.currentStation?.uuid,
            reference = title,
            referenceRecognized = state.metadata?.isRecognized == true,
            jumpCount = state.jumpCount,
        )
        sleepTimerJob = managerScope.launch {
            var fadeStarted = false
            try {
                val changed = withTimeoutOrNull(TRACK_END_CAP_MS - SLEEP_FADE_MS) {
                    playerState.first { it.currentStation == null || detector.hasChanged(it) }
                }
                if (changed != null && changed.currentStation == null) {
                    // Radio stopped: nothing left to wait for.
                    setSleepTimer(null)
                    return@launch
                }
                fadeStarted = true
                if (changed != null) fadeOut(TRACK_END_FADE_MS) else fadeOutUntil(endsAt)
                fadeStarted = false
                val radio = playerState.value
                // Also while the player waits for the network: it would go on by itself later.
                val waiting = playerController.sessionPlayer()?.playWhenReady == true
                if (radio.isPlaying || radio.isLoading || radio.isBuffering || waiting) {
                    stop(pauseOtherPlayers = false)
                } else {
                    // Paused meanwhile (e.g. a podcast took over): just end the timer.
                    setSleepTimer(null)
                }
            } finally {
                if (fadeStarted) restoreVolumeAfterFade()
            }
        }
        return true
    }

    /**
     * Pauses at the end of the podcast episode that is playing: the podcast player reports
     * the end through [PlaybackCoordinator.onEpisodeEnded]; nothing resumes afterwards. Only
     * meant while an episode plays: pausing it ([PlaybackCoordinator.onEpisodePaused]) or
     * starting the radio drops the timer.
     */
    fun setSleepTimerUntilEpisodeEnd() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepTimerEndsAtElapsedMs.value = null
        _sleepTimerMode.value = SleepTimerMode.END_OF_EPISODE
    }

    private fun onEpisodeEvent(ended: Boolean) {
        if (_sleepTimerMode.value != SleepTimerMode.END_OF_EPISODE) return
        setSleepTimer(null)
        // Ended: the episode is already stopped; make sure it stays paused. Paused by the
        // user: the timer simply no longer applies.
        if (ended) playbackCoordinator.pauseAll(except = PlaybackSource.RADIO)
    }

    private fun startSleepTimer(endsAt: Long) {
        sleepTimerJob?.cancel()
        _sleepTimerEndsAtElapsedMs.value = endsAt
        _sleepTimerMode.value = SleepTimerMode.DURATION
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
    private suspend fun fadeOutUntil(endsAt: Long) =
        fadeOut((endsAt - SystemClock.elapsedRealtime()).coerceIn(0L, SLEEP_FADE_MS))

    /** Lowers the player volume to silence over [durationMs] (see [fadeOutUntil]). */
    private suspend fun fadeOut(durationMs: Long) {
        val steps = (durationMs / SLEEP_FADE_STEP_MS).toInt()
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

    /**
     * Moves the end of the active timer [minutes] later; starts one when none runs. A
     * track or episode end timer becomes a plain timer of [minutes] from now.
     */
    fun extendSleepTimer(minutes: Int) {
        val endsAt = _sleepTimerEndsAtElapsedMs.value
        if (endsAt == null || _sleepTimerMode.value != SleepTimerMode.DURATION) {
            setSleepTimer(minutes)
            return
        }
        val base = maxOf(endsAt, SystemClock.elapsedRealtime())
        startSleepTimer(base + minutes * 60_000L)
    }

    /**
     * [pickedFrom]: the user picked this very stream among these of the station. It plays as it
     * is and stays the choice for the station until the app process ends, see
     * [StreamQualityResolver.choose].
     *
     * Choosing the stream can take a moment (directory lookup). What the user did meanwhile
     * wins: a start that was overtaken by a newer one, or by a stop, no longer plays.
     *
     * [onPhoneOnly]: start it here even when a television has the station (headphones connected).
     */
    suspend fun playStation(
        station: Station,
        automotiveMode: Boolean = false,
        pickedFrom: List<Station>? = null,
        /** False for the radio alarm: starts without the rewind buffer. */
        allowRewind: Boolean = true,
        onPhoneOnly: Boolean = false,
    ) {
        val request = ++latestRequest
        // An episode end can't come while the radio plays: don't let it linger.
        if (_sleepTimerMode.value == SleepTimerMode.END_OF_EPISODE) setSleepTimer(null)
        val selectedStation = if (pickedFrom != null) {
            streamQualityResolver.choose(station, pickedFrom)
            station
        } else {
            streamQualityResolver.resolve(
                station = station,
                automotiveMode = automotiveMode,
            )
        }
        if (request != latestRequest) return
        // Otherwise the television would take the station over again right after its start.
        if (onPhoneOnly) runCatching { externalSessionEnder?.invoke() }
        // Already on the television: go on there instead of starting it here as well.
        val mayStayRemote = !automotiveMode && !onPhoneOnly && !isAlarmActive
        if (mayStayRemote && remoteOutput?.resume(selectedStation) == true) {
            playbackCoordinator.pauseAll(except = PlaybackSource.RADIO)
            return
        }
        if (allowRewind) {
            playerController.playStation(selectedStation)
        } else {
            playerController.playStation(selectedStation, allowRewind = false)
        }
    }

    val rewindState: StateFlow<RewindState> get() = playerController.rewindState

    fun rewindBy(deltaMs: Long) = playerController.rewindBy(deltaMs)

    fun rewindToTime(broadcastMs: Long) = playerController.rewindToTime(broadcastMs)

    fun rewindToSong(songId: Long) = playerController.rewindToSong(songId)

    fun returnToLive() = playerController.returnToLive()

    fun playPreviousStation(): Station? {
        val request = ++latestRequest
        // The stream that suits the connection now, not the one it was heard with back then.
        return playerController.playPreviousStation { station ->
            streamQualityResolver.resolve(station, automotiveMode = false).takeIf { request == latestRequest }
        }
    }

    fun playNextStation() {
        latestRequest++
        playerController.playNextStation()
    }

    /**
     * Stops the radio. By default (sleep timer) any other player, e.g. a podcast, is paused
     * too; dismissing the radio mini player passes false and leaves a podcast alone.
     */
    fun stop(pauseOtherPlayers: Boolean = true) {
        // The alarm's own start is not called off by e.g. a sleep timer ending just then.
        if (!isAlarmActive) latestRequest++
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

    /** A remote output (Cast) that can play the station instead of the phone. Main thread. */
    interface RemoteOutput {
        /** Goes on with [station] there; false when it is not the one loaded (then it starts here). */
        fun resume(station: Station): Boolean
        fun togglePlayback()
    }

    private var remoteOutput: RemoteOutput? = null

    fun setRemoteOutput(output: RemoteOutput?) {
        remoteOutput = output
        if (output == null) _remotePlaying.value = null
    }

    /** Whether the current station plays on the remote output; null while that has not got it. */
    private val _remotePlaying = MutableStateFlow<Boolean?>(null)
    val remotePlaying: StateFlow<Boolean?> = _remotePlaying.asStateFlow()

    fun setRemotePlaying(playing: Boolean?) {
        _remotePlaying.value = playing
    }

    /**
     * [playerState] as the user hears it: while a television plays the station, the phone's own
     * player is paused. For controls outside the app (widget, quick-settings tile).
     */
    val audibleState: Flow<PlayerState> = combine(playerState, remotePlaying, ::audible)

    val currentAudibleState: PlayerState get() = audible(playerState.value, remotePlaying.value)

    private var externalSessionEnder: (() -> Unit)? = null

    /** A remote output registers how to end its session without stopping the phone's radio. */
    fun setExternalSessionEnder(ender: (() -> Unit)?) {
        externalSessionEnder = ender
    }

    /**
     * True while the radio alarm starts or rings: it belongs on the phone, so a remote output
     * must not take the station over by itself.
     */
    var isAlarmActive: Boolean = false
        private set

    /** Call before the alarm's station starts; ends a remote session left over from before. */
    fun beginAlarm() {
        isAlarmActive = true
        playerController.onAlarmStarting()
        runCatching { externalSessionEnder?.invoke() }
    }

    fun endAlarm() {
        isAlarmActive = false
        playerController.onAlarmOver()
    }

    /** The app is in front (called on every return to it). */
    fun onAppVisible() {
        playerController.onAppVisible()
    }

    /** Play/pause where the radio is heard: here, or on the remote output. */
    fun togglePlayPause() {
        if (_remotePlaying.value != null && !isActive(playerState.value)) {
            if (_remotePlaying.value == false) playbackCoordinator.pauseAll(except = PlaybackSource.RADIO)
            remoteOutput?.togglePlayback()
        } else {
            playerController.togglePlayPause()
        }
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

    companion object {
        private fun isActive(state: PlayerState): Boolean =
            state.isPlaying || state.isLoading || state.isBuffering

        internal fun audible(state: PlayerState, remotePlaying: Boolean?): PlayerState =
            if (remotePlaying == null || isActive(state)) state else state.copy(isPlaying = remotePlaying, error = null)

        /** Fade-out at the end of the sleep timer. */
        private const val SLEEP_FADE_MS = 60_000L
        private const val SLEEP_FADE_STEP_MS = 500L

        /** "Until the end of the track" stops at the latest after this time. */
        const val TRACK_END_CAP_MS = 20 * 60_000L

        /** Short fade when the title changed (the next track has already begun). */
        const val TRACK_END_FADE_MS = 4_000L

        /**
         * True when [state] carries a song title (from the station, or recognized by the
         * phone), i.e. "until the end of the track" works.
         */
        fun canSleepUntilTrackEnd(state: PlayerState): Boolean =
            state.currentStation != null && trackKey(state) != null

        /**
         * Identity of the current track as "Artist - Title" (the form [TitleStabilizer.isSameTitle]
         * compares); null without one.
         */
        internal fun trackKey(state: PlayerState): String? {
            val title = state.metadata?.title?.trim().orEmpty()
            val artist = state.metadata?.artist?.trim().orEmpty()
            if (title.isEmpty() && artist.isEmpty()) return null
            if (artist.isEmpty()) return title
            if (title.isEmpty()) return artist
            return "$artist - $title"
        }
    }
}

/**
 * Detects the next track for the "until the end of the track" sleep timer. Only a different,
 * non-empty title of the same station counts; a gap without a title (ads, reconnect) does
 * not, nor the same song spelled slightly differently ([TitleStabilizer.isSameTitle]).
 * Switching the station makes its current title the new reference, and so does a switch
 * between a recognized title (Pixel "Now Playing") and the station's own one: the two
 * sources spell the same song differently, so that switch alone is no track change. The same
 * goes for the user jumping to another moment while rewinding.
 */
internal class TrackChangeDetector(
    private var stationUuid: String?,
    private var reference: String?,
    private var referenceRecognized: Boolean = false,
    private var jumpCount: Int = 0,
) {
    fun hasChanged(state: PlayerState): Boolean {
        val uuid = state.currentStation?.uuid
        val key = RadioPlayerManager.trackKey(state)
        val recognized = state.metadata?.isRecognized == true
        if (uuid != stationUuid || state.jumpCount != jumpCount) {
            stationUuid = uuid
            jumpCount = state.jumpCount
            reference = key
            referenceRecognized = recognized
            return false
        }
        if (key == null) return false
        val ref = reference
        if (ref == null || recognized != referenceRecognized) {
            reference = key
            referenceRecognized = recognized
            return false
        }
        return !TitleStabilizer.isSameTitle(ref, key)
    }
}
