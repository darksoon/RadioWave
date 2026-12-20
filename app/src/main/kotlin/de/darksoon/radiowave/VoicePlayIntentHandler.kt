// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave

import android.content.Intent
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import de.darksoon.radiowave.core.data.repository.RecentRepository
import de.darksoon.radiowave.core.data.voice.VoiceSearchResolver
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.voice.VoiceSearchRequest
import de.darksoon.radiowave.core.player.RadioPlayerManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `MEDIA_PLAY_FROM_SEARCH` sent to the activity — Google Assistant on the phone ("Hey
 * Google, spiele SWR3 auf RadioWave") when it opens the app instead of talking to the media
 * session. Resolves the station like the session does ([VoiceSearchResolver]) and starts it
 * through [RadioPlayerManager], i.e. with the Wi-Fi-only rule and stream-quality choice of a
 * normal start. The activity is in the foreground at that moment, so playback may start.
 */
@Singleton
class VoicePlayIntentHandler @Inject constructor(
    private val resolver: VoiceSearchResolver,
    private val playerManager: RadioPlayerManager,
    private val recentRepository: RecentRepository,
) {
    sealed interface Outcome {
        /** When it happened ([SystemClock.elapsedRealtime]); old results are not shown. */
        val atMs: Long

        data class Playing(val station: Station, override val atMs: Long) : Outcome
        data class NotFound(val spokenText: String, override val atMs: Long) : Outcome

        /** Still worth showing — not a leftover of an earlier, closed activity. */
        fun isFresh(nowMs: Long): Boolean = nowMs - atMs in 0..MAX_OUTCOME_AGE_MS
    }

    // Outlives the activity on purpose: a rotation while the search runs must not drop it.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeRequest: Job? = null

    fun isVoicePlayIntent(intent: Intent?): Boolean =
        intent?.action == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH

    private val _outcome = MutableStateFlow<Outcome?>(null)

    /** Result of the latest request, for the activity to show; cleared by [consumeOutcome]. */
    val outcome: StateFlow<Outcome?> = _outcome.asStateFlow()

    fun consumeOutcome() {
        _outcome.value = null
    }

    /**
     * The activity is finishing: an unshown result is dropped. A request still running keeps
     * going (the station should still start); its result expires ([Outcome.isFresh]).
     */
    fun onActivityFinishing() {
        _outcome.value = null
    }

    fun handle(intent: Intent) {
        val request = VoiceSearchRequest.parse(intent.getStringExtra(VoiceSearchRequest.EXTRA_QUERY)) { key ->
            intent.getStringExtra(key)
        }
        // The newest request wins ("spiele A" … "nein, spiele B").
        activeRequest?.cancel()
        activeRequest = scope.launch {
            val match = try {
                resolver.resolve(request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Voice search failed", error)
                null
            }
            if (match == null) {
                _outcome.value = Outcome.NotFound(request.searchText.ifBlank { request.genreText }, SystemClock.elapsedRealtime())
                return@launch
            }
            playerManager.playStation(match.station)
            // Only a start the player accepted goes into the history (not e.g. one blocked by
            // "Wi-Fi only"); the player shows such a block itself.
            if (startAccepted(match.station)) recentRepository.addRecentStation(match.station)
            _outcome.value = Outcome.Playing(match.station, SystemClock.elapsedRealtime())
        }
    }

    private fun startAccepted(station: Station): Boolean =
        isStartAccepted(playerManager.playerState.value, station)

    companion object {
        private const val TAG = "RadioWaveVoice"

        /** A result older than this (e.g. from before the activity was closed) is dropped. */
        const val MAX_OUTCOME_AGE_MS = 15_000L

        /**
         * The player took [station] on: it is the current station and wasn't stopped with an
         * error before it began to load (same check as the playback service).
         */
        internal fun isStartAccepted(state: PlayerState, station: Station): Boolean {
            val current = state.currentStation ?: return false
            if (current.uuid != station.uuid && current.streamUrl != station.streamUrl) return false
            val blocked = state.error != null && !state.isLoading && !state.isBuffering && !state.isPlaying
            return !blocked
        }
    }
}
