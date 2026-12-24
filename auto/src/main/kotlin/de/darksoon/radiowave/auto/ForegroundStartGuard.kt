// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the service in the foreground between our own `startForeground()` (widget, tile,
 * reminder, alarm, media key) and the moment Media3 takes over.
 *
 * Media3 decides on every notification update whether the service belongs in the foreground, and
 * it asks its own media controller, which learns about the player one main-thread message late.
 * An update in between counts as "paused", and Media3 answers with `stopForeground()`; more than
 * ten minutes after the last playback nothing softens that. Android then refuses to let the
 * service back in from the background, and the radio or the alarm plays without a foreground
 * service. Changed media buttons did exactly this (see [MediaButtonsGate]); this is the net below
 * for any other trigger.
 *
 * Only updates that would leave the foreground are held back, only while a start is running and
 * only until Media3 has entered the foreground once. [MAX_HOLD_MS] is the limit for a start that
 * hangs. Afterwards one update makes up for the ones held back; with `leaveIfUnused` there is
 * always one, because nobody else would end the foreground state. Main thread only.
 */
internal class ForegroundStartGuard(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long,
    /** Whoever asked for the start is still working on it, or the player is loading. */
    private val starting: () -> Boolean,
    private val notificationShowing: () -> Boolean,
    /** Makes Media3 update its notification now; comes back through [allowUpdate]. */
    private val requestUpdate: () -> Unit,
    /** Leaves the foreground without Media3, which has no say before anyone has connected. */
    private val leaveForeground: () -> Unit,
) {
    private var awaitingMedia3 = false
    private var leaveIfUnused = false
    private var beganAtMs = 0L
    private var catchUp: Job? = null

    /**
     * Our own `startForeground()` succeeded. [leaveIfUnused]: whoever caused it does not leave
     * the foreground itself when nothing plays, so Media3 has to be asked.
     */
    fun begin(leaveIfUnused: Boolean = false) {
        awaitingMedia3 = true
        beganAtMs = nowMs()
        this.leaveIfUnused = leaveIfUnused
        if (leaveIfUnused) catchUpLater()
    }

    /** Media3 wants to update the notification; false = not now. */
    fun allowUpdate(startInForegroundRequired: Boolean): Boolean {
        if (startInForegroundRequired || !isHolding()) {
            // Media3 has decided, one way or the other.
            awaitingMedia3 = false
            return true
        }
        catchUpLater()
        return false
    }

    private fun catchUpLater() {
        if (catchUp?.isActive == true) return
        catchUp = scope.launch {
            while (isHolding()) delay(TICK_MS)
            // Not after whoever started it has removed the notification: it would come back.
            if (awaitingMedia3 && (leaveIfUnused || notificationShowing())) requestUpdate()
            // Media3 answers at once, but only for sessions somebody has connected to.
            if (awaitingMedia3 && leaveIfUnused) {
                awaitingMedia3 = false
                leaveForeground()
            }
        }
    }

    private fun isHolding(): Boolean {
        if (!awaitingMedia3) return false
        val elapsedMs = nowMs() - beganAtMs
        // The first moment always counts: the start itself follows right after begin().
        return elapsedMs < TICK_MS || (elapsedMs < MAX_HOLD_MS && starting())
    }

    companion object {
        const val TICK_MS = 500L

        /** Longer than the alarm waits for its station (30 s), the longest start there is. */
        const val MAX_HOLD_MS = 45_000L
    }
}
