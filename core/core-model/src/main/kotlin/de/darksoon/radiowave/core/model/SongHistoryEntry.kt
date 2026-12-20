// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

/**
 * One song a station played while the user listened ("Zuletzt gespielt"). Stored only on the
 * device; written after the title passed [TitleStabilizer], so flicker doesn't create entries.
 *
 * [rawTitle] is the StreamTitle as the station sent it, [artist]/[title] the parsed parts the
 * player showed. [playedAt] is wall-clock time (epoch millis).
 */
data class SongHistoryEntry(
    val id: Long,
    val stationUuid: String,
    val stationName: String,
    val rawTitle: String,
    val artist: String?,
    val title: String,
    val playedAt: Long,
) {
    val trackInfo: TrackInfo?
        get() = TrackInfo.fromMetadata(artist, title, stationName = null)
}
