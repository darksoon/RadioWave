// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import de.darksoon.radiowave.core.database.entity.StationEntity
import kotlinx.coroutines.flow.Flow

/**
 * DAO for cached stations.
 */
@Dao
interface StationDao {
    @Query("SELECT * FROM stations ORDER BY cachedAt DESC")
    fun getAllStations(): Flow<List<StationEntity>>

    @Query("SELECT * FROM stations WHERE uuid = :uuid LIMIT 1")
    suspend fun getStationByUuid(uuid: String): StationEntity?

    @Query("SELECT * FROM stations WHERE name = :name COLLATE NOCASE LIMIT 100")
    suspend fun getStationsByExactName(name: String): List<StationEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStation(station: StationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStations(stations: List<StationEntity>)

    @Query("DELETE FROM stations WHERE uuid = :uuid")
    suspend fun deleteStation(uuid: String)

    @Query("DELETE FROM stations")
    suspend fun deleteAllStations()

    /**
     * Drops cached stations a completed mirror sync did not deliver again (removed upstream
     * or now blocked). Stations referenced by favorites or history are kept.
     */
    @Query(
        "DELETE FROM stations WHERE cachedAt < :syncStartedAtMs " +
            "AND uuid NOT IN (SELECT stationUuid FROM favorites) " +
            "AND uuid NOT IN (SELECT stationUuid FROM recent_stations)",
    )
    suspend fun deleteStationsNotRefreshedSince(syncStartedAtMs: Long): Int

    @Query("SELECT * FROM stations WHERE name LIKE '%' || :query || '%' ORDER BY cachedAt DESC LIMIT :limit")
    suspend fun searchStations(query: String, limit: Int = 50): List<StationEntity>

    /**
     * Search with all filters applied before the [limit]. A name part of "" and null filters
     * match everything. Tags are whole words, spelled with commas for spaces ("hip,hop"); the
     * stored list is compared the same way. Order: name fit, [popularIds], [homeCountryCode],
     * stations with a logo (better kept entries), name — the table has no click counts.
     */
    @Query(
        """
        SELECT * FROM stations
        WHERE name LIKE '%' || :name || '%'
          AND (:countryCode IS NULL OR countryCode = :countryCode COLLATE NOCASE)
          AND (:tag IS NULL
            OR ',' || REPLACE(REPLACE(REPLACE(REPLACE(tags, ' ', ','), '-', ','), '/', ','), ';', ',') || ','
              LIKE '%,' || :tag || ',%'
            OR ',' || REPLACE(REPLACE(REPLACE(REPLACE(tags, ' ', ','), '-', ','), '/', ','), ';', ',') || ','
              LIKE '%,' || :secondTag || ',%'
            OR ',' || REPLACE(REPLACE(REPLACE(REPLACE(tags, ' ', ','), '-', ','), '/', ','), ';', ',') || ','
              LIKE '%,' || :thirdTag || ',%')
        ORDER BY
          CASE WHEN name = :name COLLATE NOCASE THEN 0 WHEN name LIKE :name || '%' THEN 1 ELSE 2 END,
          CASE WHEN uuid IN (:popularIds) THEN 0 ELSE 1 END,
          CASE WHEN countryCode = :homeCountryCode COLLATE NOCASE THEN 0 ELSE 1 END,
          CASE WHEN faviconUrl IS NULL OR faviconUrl = '' THEN 1 ELSE 0 END,
          name COLLATE NOCASE,
          uuid
        LIMIT :limit
        """,
    )
    suspend fun findStations(
        name: String,
        countryCode: String?,
        tag: String?,
        secondTag: String?,
        thirdTag: String?,
        popularIds: List<String>,
        homeCountryCode: String?,
        limit: Int,
    ): List<StationEntity>

    @Query("SELECT * FROM stations ORDER BY cachedAt DESC LIMIT :limit")
    suspend fun getLatestStations(limit: Int = 200): List<StationEntity>

    @Query("SELECT * FROM stations WHERE LOWER(countryCode) = LOWER(:countryCode) ORDER BY cachedAt DESC LIMIT :limit")
    suspend fun getStationsByCountryCode(countryCode: String, limit: Int = 200): List<StationEntity>

    @Query("SELECT * FROM stations WHERE tags LIKE '%' || :tag || '%' ORDER BY cachedAt DESC LIMIT :limit")
    suspend fun getStationsByTag(tag: String, limit: Int = 200): List<StationEntity>

    /** Lightweight uuid+name projection for the in-memory fuzzy-search index. */
    @Query("SELECT uuid, name FROM stations")
    suspend fun getNameIndex(): List<StationNameRow>

    @Query("SELECT * FROM stations WHERE uuid IN (:uuids)")
    suspend fun getStationsByUuids(uuids: List<String>): List<StationEntity>

    @Query("SELECT COUNT(*) FROM stations")
    suspend fun countStations(): Int
}

/** Projection row for [StationDao.getNameIndex]. */
data class StationNameRow(
    val uuid: String,
    val name: String,
)
