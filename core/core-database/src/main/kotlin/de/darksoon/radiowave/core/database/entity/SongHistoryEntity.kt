// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One song a station played while the user listened (local "recently played" list).
 * Never exported or sent anywhere; trimmed to a fixed count per station and a maximum age.
 */
@Entity(
    tableName = "song_history",
    indices = [Index(value = ["stationUuid", "playedAt"])],
)
data class SongHistoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val stationUuid: String,
    val stationName: String,
    /** StreamTitle as the station sent it. */
    val rawTitle: String,
    val artist: String?,
    val title: String,
    /** Wall-clock time in epoch millis. */
    val playedAt: Long,
)
