// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.nowplaying

import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.RecognizedTitlePolicy
import de.darksoon.radiowave.core.model.RecognizedTitlePolicy.Decision
import de.darksoon.radiowave.core.model.RecognizedTrack
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine

/**
 * Feeds recognized songs ([ExternalTrackSource]) into the player's title, following
 * [RecognizedTitlePolicy]. It only watches the player state; the player applies each
 * decision with [RecognizedTitlePolicy.applyTo]. Keeps the bookkeeping the policy needs:
 * when the current station started and when the station's own title was last showing.
 */
class RecognizedTitleMerger(
    private val nowMs: () -> Long,
    /** A pause longer than this counts as a new start (a song recognized meanwhile is not ours). */
    private val resumeGapMs: Long = RESUME_GAP_MS,
) {
    private var stationUuid: String? = null
    private var stationSinceMs: Long? = null
    private var lastStreamTitleAtMs: Long? = null
    private var hadStreamTitle = false
    private var notPlayingSinceMs: Long? = null
    private var shown: RecognizedTrack? = null
    private var dismissed: RecognizedTrack? = null

    /** Runs until cancelled; [apply] must update the player state (on the same thread). */
    suspend fun run(
        states: StateFlow<PlayerState>,
        tracks: StateFlow<RecognizedTrack?>,
        apply: (Decision) -> Unit,
    ) {
        combine(states, tracks) { state, track -> state to track }.collectLatest { (state, track) ->
            observe(state)
            while (true) {
                val decision = decide(states.value, track)
                when (decision) {
                    Decision.None -> return@collectLatest
                    is Decision.RecheckAt -> delay((decision.atMs - nowMs()).coerceAtLeast(1L))
                    else -> {
                        apply(decision)
                        return@collectLatest
                    }
                }
            }
        }
    }

    /** Updates the bookkeeping for [state]. */
    fun observe(state: PlayerState) {
        val now = nowMs()
        val uuid = state.currentStation?.uuid
        if (uuid != stationUuid) {
            stationUuid = uuid
            stationSinceMs = now
            lastStreamTitleAtMs = null
            hadStreamTitle = false
            notPlayingSinceMs = null
            shown = null
        }
        if (state.isPlaying) {
            val pausedSince = notPlayingSinceMs
            if (pausedSince != null && now - pausedSince > resumeGapMs) stationSinceMs = now
            notPlayingSinceMs = null
        } else if (notPlayingSinceMs == null) {
            notPlayingSinceMs = now
        }
        val hasStreamTitle = RecognizedTitlePolicy.hasStationTitle(state.metadata, state.currentStation?.name.orEmpty())
        // A title that was showing until now counts as "now": the station only just stopped
        // sending it.
        if (hasStreamTitle || hadStreamTitle) lastStreamTitleAtMs = now
        hadStreamTitle = hasStreamTitle
    }

    /** The decision for [state]; remembers what it tells the player to show. */
    fun decide(state: PlayerState, track: RecognizedTrack?): Decision {
        val decision = RecognizedTitlePolicy.decide(
            state = state,
            track = track,
            shown = shown,
            stationSinceMs = stationSinceMs,
            lastStreamTitleAtMs = lastStreamTitleAtMs,
            nowMs = nowMs(),
            dismissed = dismissed,
        )
        when (decision) {
            is Decision.Show -> shown = decision.track
            Decision.Clear -> {
                // Taken off the screen: this song does not come back (no flicker).
                dismissed = track ?: shown
                shown = null
            }
            Decision.Unmark -> shown = null
            else -> Unit
        }
        return decision
    }

    companion object {
        const val RESUME_GAP_MS = 10_000L
    }
}
