// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.preload

import de.darksoon.radiowave.core.model.Station

/**
 * When neighbouring stations may be prepared ahead of a station switch. Pure, so every rule
 * is covered by unit tests; [DeviceConditions] reads the device state.
 */
object NeighborPreloadPolicy {

    /** Everything the decision depends on. */
    data class Conditions(
        /** Settings → "Preload neighbouring stations" (opt-in, off by default). */
        val settingEnabled: Boolean,
        /** The radio is actually playing — no preparation in the background without playback. */
        val isPlaying: Boolean,
        /** Wi-Fi or Ethernet that Android considers unmetered. Never mobile data or a hotspot. */
        val onUnmeteredWifi: Boolean,
        /** Android's battery saver. */
        val powerSaveMode: Boolean,
        /** The app's own thermal mode (Settings → "Thermal mode"). */
        val thermalModeSetting: Boolean,
        /** The device reports thermal throttling (PowerManager thermal status ≥ moderate). */
        val deviceThrottling: Boolean,
    )

    enum class Decision {
        ALLOWED,
        DISABLED,
        NOT_PLAYING,
        NOT_ON_WIFI,
        POWER_SAVE,
        THERMAL,
    }

    fun decide(conditions: Conditions): Decision = when {
        !conditions.settingEnabled -> Decision.DISABLED
        !conditions.isPlaying -> Decision.NOT_PLAYING
        !conditions.onUnmeteredWifi -> Decision.NOT_ON_WIFI
        conditions.powerSaveMode -> Decision.POWER_SAVE
        conditions.thermalModeSetting || conditions.deviceThrottling -> Decision.THERMAL
        else -> Decision.ALLOWED
    }

    /** At most this many stations are prepared at a time (next and previous). */
    const val MAX_NEIGHBORS = 2

    /**
     * The stations "next" and "previous" would play from [queue] (wrapping around like
     * the skip buttons do): next first, then previous. Empty when [current] isn't in the
     * queue or the queue has nothing else.
     */
    fun neighbors(queue: List<Station>, current: Station, max: Int = MAX_NEIGHBORS): List<Station> {
        val playable = queue.filter { it.streamUrl.isNotBlank() }
        val index = playable.indexOfFirst { it.uuid == current.uuid || it.streamUrl == current.streamUrl }
        if (index < 0 || playable.size < 2 || max <= 0) return emptyList()
        val next = playable[(index + 1).mod(playable.size)]
        val previous = playable[(index - 1).mod(playable.size)]
        return listOf(next, previous)
            .filterNot { it.uuid == current.uuid || it.streamUrl == current.streamUrl }
            .distinctBy { it.uuid }
            .take(max)
    }
}
