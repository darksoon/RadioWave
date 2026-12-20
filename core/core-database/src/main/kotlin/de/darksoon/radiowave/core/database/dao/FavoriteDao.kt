// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import de.darksoon.radiowave.core.database.entity.FavoriteEntity
import kotlinx.coroutines.flow.Flow

/**
 * DAO for favorite stations.
 */
@Dao
interface FavoriteDao {
    @Query("SELECT * FROM favorites ORDER BY sortOrder ASC, addedAt DESC")
    fun getAllFavorites(): Flow<List<FavoriteEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addFavorite(favorite: FavoriteEntity)

    @Delete
    suspend fun removeFavorite(favorite: FavoriteEntity)

    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE stationUuid = :uuid)")
    fun isFavorite(uuid: String): Flow<Boolean>

    /** One-shot (non-Flow) variant for use inside [toggleFavorite]'s transaction. */
    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE stationUuid = :uuid)")
    suspend fun isFavoriteOnce(uuid: String): Boolean

    @Query("DELETE FROM favorites WHERE stationUuid = :uuid")
    suspend fun deleteByUuid(uuid: String)

    /** Moves the favorite [uuid] into [folderId] (null = no folder). No-op for non-favorites. */
    @Query("UPDATE favorites SET folderId = :folderId WHERE stationUuid = :uuid")
    suspend fun setFolder(uuid: String, folderId: Long?)

    /**
     * Like [setFolder], but only for a favorite that has no folder yet — used by the import so
     * a backup never moves a favorite the user already filed somewhere else.
     */
    @Query("UPDATE favorites SET folderId = :folderId WHERE stationUuid = :uuid AND folderId IS NULL")
    suspend fun setFolderIfUnfiled(uuid: String, folderId: Long)

    /** Returns the current maximum sortOrder, or null if no favorites exist. */
    @Query("UPDATE favorites SET sortOrder = :sortOrder WHERE stationUuid = :uuid")
    suspend fun updateSortOrder(uuid: String, sortOrder: Int)

    /** Rewrites only the order; rows not in [stationIds] (or removed meanwhile) stay untouched. */
    @Transaction
    suspend fun updateSortOrders(stationIds: List<String>) {
        stationIds.forEachIndexed { index, uuid -> updateSortOrder(uuid, index) }
    }

    @Query("SELECT MAX(sortOrder) FROM favorites")
    suspend fun getMaxSortOrder(): Int?

    /**
     * Atomically checks the current favorite state and flips it. `@Transaction` wraps this
     * whole default body in one SQLite transaction, so two overlapping calls for the same
     * station (e.g. a rapid double-tap, or Android Auto and the phone UI toggling at nearly
     * the same moment) can no longer both read the same pre-toggle state and take the same
     * branch — the second call always sees the first call's committed write.
     */
    @Transaction
    suspend fun toggleFavorite(favorite: FavoriteEntity) {
        if (isFavoriteOnce(favorite.stationUuid)) {
            deleteByUuid(favorite.stationUuid)
        } else {
            val nextSortOrder = (getMaxSortOrder() ?: -1) + 1
            addFavorite(favorite.copy(sortOrder = nextSortOrder))
        }
    }

    /**
     * Adds [favorite] only if no favorite with the same `stationUuid` already exists, appending
     * it to the end of the sort order. Used by favorites import, where re-importing a backup
     * (or a backup that overlaps with current favorites) must never overwrite or duplicate an
     * existing favorite. `@Transaction` gives the same check-then-act atomicity as
     * [toggleFavorite], so imports racing a concurrent toggle of the same station can't both
     * act on the same pre-write state. Returns true if the favorite was added.
     */
    @Transaction
    suspend fun addFavoriteIfAbsent(favorite: FavoriteEntity): Boolean {
        if (isFavoriteOnce(favorite.stationUuid)) return false
        val nextSortOrder = (getMaxSortOrder() ?: -1) + 1
        addFavorite(favorite.copy(sortOrder = nextSortOrder))
        return true
    }
}

