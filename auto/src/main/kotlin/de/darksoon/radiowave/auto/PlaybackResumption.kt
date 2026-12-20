package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.model.Station
import java.util.Locale

/**
 * Picks the station for Media3 playback resumption (play on a headset / Bluetooth device /
 * the system media card while the player has nothing loaded, typically after a reboot or
 * after the process was killed).
 *
 * Order: the last played station (persisted in settings) → the first favorite → the first
 * recent. Only http(s) streams qualify; everything else is skipped so a broken or foreign
 * URI can never be handed to the player through this path.
 */
internal object PlaybackResumption {

    fun pickStation(
        lastStation: Station?,
        favorites: List<Station>,
        recents: List<Station>,
    ): Station? {
        return sequence {
            lastStation?.let { yield(it) }
            yieldAll(favorites)
            yieldAll(recents)
        }.firstOrNull { isResumableStreamUrl(it.streamUrl) }
    }

    fun isResumableStreamUrl(url: String): Boolean {
        val scheme = url.trim().substringBefore("://", missingDelimiterValue = "").lowercase(Locale.ROOT)
        return scheme == "http" || scheme == "https"
    }
}
