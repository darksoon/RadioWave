// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

/** IDs of the launcher shortcuts that start a station (pinned and dynamic). */
object StationShortcutIds {
    const val PREFIX = "station:"

    // Station description carried by shortcut and playback-service intents.
    const val EXTRA_STATION_UUID = "de.darksoon.radiowave.extra.STATION_UUID"
    const val EXTRA_STATION_NAME = "de.darksoon.radiowave.extra.STATION_NAME"
    const val EXTRA_STREAM_URL = "de.darksoon.radiowave.extra.STREAM_URL"
    const val EXTRA_FAVICON_URL = "de.darksoon.radiowave.extra.FAVICON_URL"
    const val EXTRA_HOMEPAGE_URL = "de.darksoon.radiowave.extra.HOMEPAGE_URL"
    const val EXTRA_COUNTRY = "de.darksoon.radiowave.extra.COUNTRY"

    fun forStation(uuid: String): String = PREFIX + uuid

    fun stationUuid(shortcutId: String): String? =
        shortcutId.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.takeIf { it.isNotEmpty() }
}
