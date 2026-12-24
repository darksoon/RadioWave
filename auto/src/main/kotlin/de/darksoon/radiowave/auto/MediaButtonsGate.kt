// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.model.PlayerState

/**
 * Decides when changed media buttons (bookmark, notification settings) may be handed to Media3.
 *
 * New buttons make Media3 rebuild the notification at once, based on what its own controller
 * knows about the player. That controller learns about a start one main-thread message later.
 * Buttons changed right at a start from the background (widget, tile, alarm, media key) would
 * therefore count as "paused": Media3 takes the service out of the foreground, and Android may
 * refuse to let it back in. A start clears the song title and with it the bookmark, so this is the
 * normal case, not a rare race. While paused, new buttons also bring back a notification the
 * user has swiped away.
 *
 * So: at once while the radio plays (also while it rebuffers or changes station), never during
 * a start until sound is there, and while paused only where someone sees the buttons. After a
 * failed start or a stop the same rule as for a pause applies, but only once things have
 * settled: whoever started the radio has taken its notification down again, no retry is running
 * and Media3 knows the final state. Anything still held back follows as soon as the radio
 * plays. Main thread only.
 */
internal class MediaButtonsGate(
    private val playerState: () -> PlayerState,
    /**
     * Someone outside the app's screens is starting the radio right now (widget, tile, alarm,
     * media key, car), also before the player shows it and between two attempts.
     */
    private val startPending: () -> Boolean,
    private val carConnected: () -> Boolean,
    private val notificationShowing: () -> Boolean,
    private val refresh: () -> Unit,
    /** Calls [recheck] in a moment; a newer request replaces the earlier one. */
    private val recheckLater: () -> Unit,
) {
    private var pending = false

    // The radio has played since the last pause, so Media3's controller knows it is running.
    private var running = false

    /** The buttons changed. */
    fun request() {
        pending = true
        flush()
    }

    /** Playing, loading, error or station changed. */
    fun onPlayerStateChanged() = flush()

    /** Nothing has changed since [recheckLater]: is it over now? */
    fun recheck() = flush(settled = true)

    private fun flush(settled: Boolean = false) {
        val state = playerState()
        val starting = state.isLoading || state.isBuffering
        when {
            state.isPlaying -> running = true
            !starting -> running = false
        }
        if (!pending) return
        val failedOrStopped = state.currentStation == null || state.error != null
        val allowed = when {
            running -> true
            starting -> false
            startPending() || (failedOrStopped && !settled) -> {
                recheckLater()
                false
            }
            else -> carConnected() || notificationShowing()
        }
        if (!allowed) return
        pending = false
        refresh()
    }
}
