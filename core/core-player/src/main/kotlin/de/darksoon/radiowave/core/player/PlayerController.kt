// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import de.darksoon.radiowave.core.model.PlayerError
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.RewindState
import de.darksoon.radiowave.core.model.Station
import androidx.media3.common.Player
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Interface for the audio player controller.
 */
interface PlayerController {
    val playerState: StateFlow<PlayerState>

    /** Rewinding the live stream; stays OFF while the setting is off. */
    val rewindState: StateFlow<RewindState> get() = REWIND_OFF

    suspend fun playStation(station: Station)

    /** [allowRewind] false: never buffer this playback (radio alarm). */
    suspend fun playStation(station: Station, allowRewind: Boolean) {
        playStation(station)
    }

    /** Moves the audible moment by [deltaMs]; past the live moment means [returnToLive]. */
    fun rewindBy(deltaMs: Long) = Unit

    /** Jumps to a time between [RewindState.startMs] and [RewindState.liveMs]. */
    fun rewindToTime(broadcastMs: Long) = Unit

    /** Jumps to the start of a song of [RewindState.songs]. */
    fun rewindToSong(songId: Long) = Unit

    /** Goes on with the live moment; also resumes a paused stream. */
    fun returnToLive() = Unit

    /**
     * Back to the station before; returns it, or null when there is none. [prepare] may pick
     * another stream of it; null calls the start off.
     */
    fun playPreviousStation(prepare: suspend (Station) -> Station? = { it }): Station?
    fun playNextStation()
    fun togglePlayPause()
    fun pauseForExternalPlayback()
    fun toggleMute()
    fun ensureSessionPlayer(): Player

    /** The same player for the media session: shows "connecting" while a start is still being tried. */
    fun ensureSessionView(): Player = ensureSessionPlayer()

    fun setAutomotivePerformanceModeEnabled(enabled: Boolean)

    /**
     * Registers a listener invoked (on the player's application thread) whenever the
     * underlying ExoPlayer is (re)created — e.g. after a buffer-profile/thermal/automotive
     * change releases and rebuilds it, with the new [ensureSessionView]. The MediaLibrarySession
     * must re-bind to it via this callback, otherwise it keeps forwarding transport commands
     * to a released player. Pass null to clear.
     */
    fun setOnSessionPlayerChangedListener(listener: ((Player) -> Unit)?)

    /**
     * Someone picked another entry of the playlist (Android Auto's queue) directly on the
     * player. The listener starts that station through [playStation] and returns true; without
     * one (or on false) the current station keeps playing. Pass null to clear.
     */
    fun setOnQueueItemSelectedListener(listener: ((mediaId: String) -> Boolean)?) = Unit

    /**
     * The radio alarm wakes with [stationUuid]: until [onAlarmOver] that station plays as an
     * alarm sound, see [AlarmSound]. Call before its start. Only where Android needs that, or
     * with [force].
     */
    fun enterAlarmSound(stationUuid: String, force: Boolean = false) = Unit

    /**
     * The radio alarm is about to start: until [onAlarmOver] the radio plays on when headphones
     * or a Bluetooth device disappear, instead of pausing.
     */
    fun onAlarmStarting() = Unit

    /** The alarm is over. A station still playing becomes a media sound as soon as Android allows it. */
    fun onAlarmOver() = Unit

    /** The app itself (not the alarm screen) is in front: media sound is allowed now. */
    fun onAppVisible() = Unit

    fun sessionPlayer(): Player?
    fun stop()
    fun release()
}

private val REWIND_OFF: StateFlow<RewindState> = MutableStateFlow(RewindState())
