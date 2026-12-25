// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.model.PlayerNotice
import de.darksoon.radiowave.core.model.PlayerState

/** When a radio that is already on may replace the alarm. Pure rules for [RadioAlarmRequests]. */
internal object AlarmWakeRules {
    /** Sound really comes out of the player (not: muted, connecting, a stream of silence). */
    private fun isAudible(state: PlayerState): Boolean =
        state.isPlaying && !state.isMuted && state.notice != PlayerNotice.SilentStream

    /**
     * The user already listens, so the alarm stays quiet. [asleep]: a sleep timer runs, i.e.
     * the user fell asleep with the radio.
     */
    fun isAlreadyListening(state: PlayerState, mediaVolume: Int, asleep: Boolean): Boolean =
        !asleep && mediaVolume > 0 && isAudible(state)

    /**
     * The running station can wake the user once unmuted and at the alarm volume. Anything
     * else (connecting, silent) needs a start of its own with the fallback tone behind it.
     */
    fun canWakeWithRunningStation(state: PlayerState): Boolean =
        state.isPlaying && state.notice != PlayerNotice.SilentStream
}
