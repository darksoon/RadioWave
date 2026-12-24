// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.model.PlayerState

/**
 * Decides when changed media buttons (heart, notification settings) may be handed to Media3.
 *
 * New buttons make Media3 rebuild the notification at once, based on what its own controller
 * knows about the player. That controller learns about a start one main-thread message later.
 * Buttons changed right at a start from the background (widget, tile, alarm, media key) would
 * therefore count as "paused": Media3 takes the service out of the foreground, and Android may
 * refuse to let it back in. A start clears the song title and with it the heart, so this is the
 * normal case, not a rare race. While paused, new buttons also bring back a notification the
 * user has swiped away.
 *
 * So: at once while the radio plays (also while it rebuffers or changes station), never during
 * a start until sound is there, and while paused only where someone sees the buttons. Anything
 * held back follows as soon as the radio plays. Main thread only.
 */
internal class MediaButtonsGate(
    private val playerState: () -> PlayerState,
    private val carConnected: () -> Boolean,
    private val notificationShowing: () -> Boolean,
    private val refresh: () -> Unit,
) {
    private var pending = false

    // The radio has played since the last pause, so Media3's controller knows it is running.
    private var running = false

    /** The buttons changed. */
    fun request() {
        pending = true
        flush()
    }

    /** Playing, loading or paused changed. */
    fun onPlayerStateChanged() = flush()

    private fun flush() {
        val state = playerState()
        val starting = state.isLoading || state.isBuffering
        when {
            state.isPlaying -> running = true
            !starting -> running = false
        }
        if (!pending) return
        val allowed = when {
            running -> true
            starting -> false
            // A failed start: whoever started it takes the notification down again.
            state.currentStation == null || state.error != null -> false
            else -> carConnected() || notificationShowing()
        }
        if (!allowed) return
        pending = false
        refresh()
    }
}
