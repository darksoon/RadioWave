// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import de.darksoon.radiowave.core.database.entity.ListeningDayEntity
import de.darksoon.radiowave.core.database.entity.ListeningSongEntity
import de.darksoon.radiowave.core.model.ListeningCalendar
import kotlinx.coroutines.flow.Flow

/**
 * DAO for the local listening statistics. Day bounds are epoch days, inclusive.
 */
@Dao
abstract class ListeningStatsDao {

    @Query(
        "SELECT day, SUM(listenedMs) AS totalMs FROM listening_days " +
            "WHERE day BETWEEN :fromDay AND :toDay GROUP BY day",
    )
    abstract fun observeDayTotals(fromDay: Long, toDay: Long): Flow<List<DayTotalRow>>

    // With MAX(day) in the query SQLite takes stationName from the newest row (the current name).
    @Query(
        "SELECT stationUuid, stationName, SUM(listenedMs) AS totalMs, MAX(day) AS lastDay FROM listening_days " +
            "WHERE day BETWEEN :fromDay AND :toDay GROUP BY stationUuid " +
            "ORDER BY totalMs DESC, lastDay DESC LIMIT :limit",
    )
    abstract fun observeTopStations(fromDay: Long, toDay: Long, limit: Int): Flow<List<TopStationRow>>

    @Query(
        "SELECT artist, title, SUM(plays) AS totalPlays, MAX(day) AS lastDay FROM listening_songs " +
            "WHERE day BETWEEN :fromDay AND :toDay GROUP BY artistKey, titleKey " +
            "ORDER BY totalPlays DESC, lastDay DESC LIMIT :limit",
    )
    abstract fun observeTopSongs(fromDay: Long, toDay: Long, limit: Int): Flow<List<TopSongRow>>

    @Query(
        "SELECT artist, SUM(plays) AS totalPlays, MAX(day) AS lastDay FROM listening_songs " +
            "WHERE day BETWEEN :fromDay AND :toDay GROUP BY artistKey " +
            "ORDER BY totalPlays DESC, lastDay DESC LIMIT :limit",
    )
    abstract fun observeTopArtists(fromDay: Long, toDay: Long, limit: Int): Flow<List<TopArtistRow>>

    @Query("SELECT EXISTS(SELECT 1 FROM listening_days) OR EXISTS(SELECT 1 FROM listening_songs)")
    abstract fun observeHasData(): Flow<Boolean>

    /** Adds the given times and plays to what is already stored for the same day. */
    @Transaction
    open suspend fun add(days: List<ListeningDayEntity>, songs: List<ListeningSongEntity>) {
        for (row in days) {
            insertDay(row.copy(listenedMs = 0L))
            addToDay(row.day, row.stationUuid, row.stationName, row.listenedMs)
        }
        for (row in songs) {
            insertSong(row.copy(plays = 0))
            addToSong(row.day, row.artistKey, row.titleKey, row.plays)
        }
    }

    /**
     * Retention for everything before [beforeDay]: listening times are merged per month and
     * weekday ([ListeningCalendar.compactedDay]), songs are deleted. Safe to repeat.
     */
    @Transaction
    open suspend fun compact(beforeDay: Long) {
        for (row in getDaysBefore(beforeDay)) {
            val target = ListeningCalendar.compactedDay(row.day)
            if (target == row.day) continue
            insertDay(row.copy(day = target, listenedMs = 0L))
            addToDay(target, row.stationUuid, row.stationName, row.listenedMs)
            deleteDay(row.day, row.stationUuid)
        }
        deleteSongsBefore(beforeDay)
    }

    @Transaction
    open suspend fun clearAll() {
        clearDays()
        clearSongs()
    }

    @Query("DELETE FROM listening_days WHERE stationUuid = :stationUuid")
    abstract suspend fun deleteStation(stationUuid: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertDay(row: ListeningDayEntity)

    @Query(
        "UPDATE listening_days SET listenedMs = listenedMs + :listenedMs, stationName = :stationName " +
            "WHERE day = :day AND stationUuid = :stationUuid",
    )
    protected abstract suspend fun addToDay(day: Long, stationUuid: String, stationName: String, listenedMs: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertSong(row: ListeningSongEntity)

    @Query(
        "UPDATE listening_songs SET plays = plays + :plays " +
            "WHERE day = :day AND artistKey = :artistKey AND titleKey = :titleKey",
    )
    protected abstract suspend fun addToSong(day: Long, artistKey: String, titleKey: String, plays: Int)

    @Query("SELECT * FROM listening_days WHERE day < :beforeDay ORDER BY day")
    protected abstract suspend fun getDaysBefore(beforeDay: Long): List<ListeningDayEntity>

    @Query("DELETE FROM listening_days WHERE day = :day AND stationUuid = :stationUuid")
    protected abstract suspend fun deleteDay(day: Long, stationUuid: String)

    @Query("DELETE FROM listening_songs WHERE day < :beforeDay")
    protected abstract suspend fun deleteSongsBefore(beforeDay: Long)

    @Query("DELETE FROM listening_days")
    protected abstract suspend fun clearDays()

    @Query("DELETE FROM listening_songs")
    protected abstract suspend fun clearSongs()
}

/** Projection rows of [ListeningStatsDao]. */
data class DayTotalRow(val day: Long, val totalMs: Long)

data class TopStationRow(val stationUuid: String, val stationName: String, val totalMs: Long, val lastDay: Long)

data class TopSongRow(val artist: String, val title: String, val totalPlays: Int, val lastDay: Long)

data class TopArtistRow(val artist: String, val totalPlays: Int, val lastDay: Long)
