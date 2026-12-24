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
 * hangs. Afterwards one update makes up for the ones held back. Main thread only.
 */
internal class ForegroundStartGuard(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long,
    /** Whoever asked for the start is still working on it, or the player is loading. */
    private val starting: () -> Boolean,
    private val notificationShowing: () -> Boolean,
    /** Makes Media3 update its notification now; comes back through [allowUpdate]. */
    private val requestUpdate: () -> Unit,
) {
    private var awaitingMedia3 = false
    private var beganAtMs = 0L
    private var catchUp: Job? = null

    /** Our own `startForeground()` succeeded. */
    fun begin() {
        awaitingMedia3 = true
        beganAtMs = nowMs()
    }

    /** Media3 wants to update the notification; false = not now. */
    fun allowUpdate(startInForegroundRequired: Boolean): Boolean {
        if (startInForegroundRequired) awaitingMedia3 = false
        if (!isHolding()) return true
        if (catchUp?.isActive != true) {
            catchUp = scope.launch {
                while (isHolding()) delay(TICK_MS)
                // Not after whoever started it has removed the notification: it would come back.
                if (notificationShowing()) requestUpdate()
            }
        }
        return false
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
