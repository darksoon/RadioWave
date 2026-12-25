// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database.entity

import androidx.room.Entity

/**
 * Listening time of one station on one local calendar day (opt-in listening statistics).
 * [day] is an epoch day. Never exported or sent anywhere; old days are merged, see
 * ListeningStatsDao.compact.
 */
@Entity(tableName = "listening_days", primaryKeys = ["day", "stationUuid"])
data class ListeningDayEntity(
    val day: Long,
    val stationUuid: String,
    val stationName: String,
    val listenedMs: Long,
)

/** How often a song was heard on one local calendar day, whatever the station. */
@Entity(tableName = "listening_songs", primaryKeys = ["day", "artistKey", "titleKey"])
data class ListeningSongEntity(
    val day: Long,
    /** Normalized artist and title: spelling variants of the same song count together. */
    val artistKey: String,
    val titleKey: String,
    val artist: String,
    val title: String,
    val plays: Int,
)
