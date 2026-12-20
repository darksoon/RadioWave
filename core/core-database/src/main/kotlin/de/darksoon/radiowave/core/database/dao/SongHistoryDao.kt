// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import de.darksoon.radiowave.core.database.entity.SongHistoryEntity
import kotlinx.coroutines.flow.Flow

/**
 * DAO for the per-station song history. Newest first everywhere.
 */
@Dao
abstract class SongHistoryDao {

    @Query(
        "SELECT * FROM song_history WHERE stationUuid = :stationUuid " +
            "ORDER BY playedAt DESC, id DESC LIMIT :limit",
    )
    abstract fun observeForStation(stationUuid: String, limit: Int): Flow<List<SongHistoryEntity>>

    @Query(
        "SELECT * FROM song_history WHERE stationUuid = :stationUuid " +
            "ORDER BY playedAt DESC, id DESC LIMIT 1",
    )
    abstract suspend fun latestForStation(stationUuid: String): SongHistoryEntity?

    @Query("SELECT COUNT(*) FROM song_history WHERE stationUuid = :stationUuid")
    abstract suspend fun countForStation(stationUuid: String): Int

    @Query("SELECT COUNT(*) FROM song_history")
    abstract suspend fun countAll(): Int

    @Insert
    abstract suspend fun insert(entry: SongHistoryEntity): Long

    /** Keeps the newest [keep] entries of the station, deletes the rest. */
    @Query(
        "DELETE FROM song_history WHERE stationUuid = :stationUuid AND id NOT IN (" +
            "SELECT id FROM song_history WHERE stationUuid = :stationUuid " +
            "ORDER BY playedAt DESC, id DESC LIMIT :keep)",
    )
    abstract suspend fun trimStation(stationUuid: String, keep: Int)

    @Query("DELETE FROM song_history WHERE playedAt < :cutoff")
    abstract suspend fun deleteOlderThan(cutoff: Long)

    @Query("DELETE FROM song_history")
    abstract suspend fun clearAll()

    @Query("DELETE FROM song_history WHERE stationUuid = :stationUuid")
    abstract suspend fun deleteStation(stationUuid: String)

    /**
     * Insert plus the per-station limit in one transaction (uses the stationUuid index). The
     * age clean-up ([deleteOlderThan]) runs separately and rarely — it scans the table.
     */
    @Transaction
    open suspend fun insertAndTrim(entry: SongHistoryEntity, keepPerStation: Int) {
        insert(entry)
        trimStation(entry.stationUuid, keepPerStation)
    }
}
