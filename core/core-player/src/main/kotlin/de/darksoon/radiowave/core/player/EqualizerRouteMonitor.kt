// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the equalizer's output check ([check]) in step with the audio route.
 *
 * - While audio plays, [check] runs every [intervalMs]; some route switches arrive
 *   without any callback.
 * - A device or route callback ([onRouteChanged]) checks at once and again after
 *   [settleDelayMs]: when Bluetooth connects, the device appears before media is actually
 *   routed to it, so the first check alone would still see the speaker.
 * - [stop] ends all checks, e.g. when the player is torn down while still playing (its
 *   listener is removed first, so no "stopped playing" event would end the polling).
 */
internal class EqualizerRouteMonitor(
    private val scope: CoroutineScope,
    private val intervalMs: Long,
    private val settleDelayMs: Long,
    private val check: () -> Unit,
) {
    private var pollJob: Job? = null
    private var settleJob: Job? = null

    val isPolling: Boolean get() = pollJob?.isActive == true

    fun setPlaying(playing: Boolean) {
        check()
        if (!playing) {
            pollJob?.cancel()
            pollJob = null
            return
        }
        if (isPolling) return
        pollJob = scope.launch {
            while (isActive) {
                delay(intervalMs)
                check()
            }
        }
    }

    fun onRouteChanged() {
        check()
        settleJob?.cancel()
        settleJob = scope.launch {
            delay(settleDelayMs)
            check()
        }
    }

    fun stop() {
        pollJob?.cancel()
        pollJob = null
        settleJob?.cancel()
        settleJob = null
    }
}
