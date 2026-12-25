// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

/**
 * Tells "live" from "behind live". Even live audio is some seconds old (the player's own
 * buffer), and how many depends on the server; that delay is measured while the user follows
 * the live stream and subtracted afterwards.
 */
internal class LiveTracker {
    /** True until the user goes back or pauses for longer than a moment. */
    var isLive = true
        private set

    /** The user went back on purpose, so only catching up or [goLive] ends it. */
    private var isRewound = false

    /** Delay between the broadcast and the audible moment when live. */
    var liveDelayMs = 0L
        private set

    /**
     * @param delayMs time since the audible moment was on air
     * @param paused the user does not want playback right now
     * @param afterGap the audible moment is the first audio after a gap. After a pause that is the
     * live stream again; for somebody who went back it is just as far behind as before.
     * @return how far behind live the audible moment is; 0 when live
     */
    fun update(delayMs: Long, paused: Boolean, afterGap: Boolean = false): Long {
        val behindMs = (delayMs - liveDelayMs).coerceAtLeast(0L)
        if (isLive) {
            if (!paused) {
                liveDelayMs = delayMs
                return 0L
            }
            if (behindMs <= SHORT_PAUSE_MS) return 0L
            isLive = false
        } else if (!paused && (behindMs < CAUGHT_UP_MS || (afterGap && !isRewound))) {
            goLive()
            liveDelayMs = delayMs
            return 0L
        }
        return behindMs
    }

    fun leaveLive() {
        isLive = false
        isRewound = true
    }

    fun goLive() {
        isLive = true
        isRewound = false
    }

    private companion object {
        const val SHORT_PAUSE_MS = 3_000L
        const val CAUGHT_UP_MS = 1_000L
    }
}
