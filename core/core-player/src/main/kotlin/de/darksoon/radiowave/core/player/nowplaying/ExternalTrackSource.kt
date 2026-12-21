// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.nowplaying

import de.darksoon.radiowave.core.model.RecognizedTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Songs recognised outside the stream — today only Pixel "Now Playing" via
 * [NowPlayingListenerService]. Holds the latest song in memory only; nothing is written to
 * disk or sent anywhere. The player decides with
 * [de.darksoon.radiowave.core.model.RecognizedTitlePolicy] whether it is used.
 */
@Singleton
class ExternalTrackSource @Inject constructor() {

    private val _track = MutableStateFlow<RecognizedTrack?>(null)
    val track: StateFlow<RecognizedTrack?> = _track.asStateFlow()

    /** A recognised song; the same song again only refreshes its time. */
    fun publish(title: String, artist: String, atElapsedMs: Long) {
        _track.update { RecognizedTrack(title = title, artist = artist, recognizedAtMs = atElapsedMs) }
    }

    fun clear() {
        _track.value = null
    }
}
