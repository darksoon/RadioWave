// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

/**
 * Android Auto (and the car behind it) often sends "play" by itself right after connecting. With
 * nothing loaded, Media3 turns that into playback resumption — which would start the radio without
 * any action by the driver (Auto quality rule MA-1: no autoplay). Such a play only counts when the
 * user enabled "Autoplay on Android Auto connect".
 *
 * A play within [windowMs] after the car connected is treated as the automatic one; later plays
 * (the driver pressing play) are allowed as before. Simple on purpose: the connection moment is
 * the only signal that tells the two apart.
 */
internal class CarConnectPlayGuard(
    private val now: () -> Long,
    private val windowMs: Long = DEFAULT_WINDOW_MS,
) {
    private var connectedAtMs: Long? = null

    /** A car session started (Android Auto controller connected / projection began). */
    fun onCarConnected() {
        connectedAtMs = now()
    }

    fun onCarDisconnected() {
        connectedAtMs = null
    }

    /** Whether a play request on an empty player may resume playback now. */
    fun allowsResumption(autoPlayOnConnect: Boolean): Boolean {
        if (autoPlayOnConnect) return true
        val connectedAt = connectedAtMs ?: return true
        return now() - connectedAt >= windowMs
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 15_000L
    }
}
