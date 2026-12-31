// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/**
 * The radio player as the media session (car, notification, headset) sees it.
 *
 * ExoPlayer is idle, with an error, between two attempts to connect. Passed on as it is, the car
 * is told "nothing there" or "error" although the app goes on trying, and may leave the player
 * screen. While [isConnecting] says that a start is on its way, this reports buffering instead.
 *
 * State is only passed on once a change is complete, so the stop() that belongs to every restart
 * is no longer seen outside either.
 *
 * With one station loaded there is no next entry, so the steering wheel's next/previous would be
 * dropped before they reach the service, which knows the neighbours. [offersNeighbours] (car
 * connected) keeps them available.
 */
@OptIn(UnstableApi::class)
internal class RadioSessionPlayer(
    player: Player,
    private val isConnecting: () -> Boolean,
    private val offersNeighbours: () -> Boolean = { false },
) : ForwardingSimpleBasePlayer(player) {

    /** [isConnecting] or [offersNeighbours] may have changed without the player noticing. Main thread only. */
    fun refresh() = invalidateState()

    override fun getState(): State {
        val state = withNeighbours(super.getState())
        val inactive = state.playbackState == Player.STATE_IDLE || state.playbackState == Player.STATE_ENDED
        if (!inactive || !state.playWhenReady || state.timeline.isEmpty || !isConnecting()) return state
        return state.buildUpon()
            .setPlayerError(null)
            .setPlaybackState(Player.STATE_BUFFERING)
            .build()
    }

    private fun withNeighbours(state: State): State {
        if (state.timeline.isEmpty || !offersNeighbours()) return state
        val commands = state.availableCommands.buildUpon()
            .addAll(
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            )
            .build()
        return state.buildUpon().setAvailableCommands(commands).build()
    }
}
