// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import de.darksoon.radiowave.core.database.entity.FavoriteFolderEntity
import kotlinx.coroutines.flow.Flow

/**
 * DAO for favorite folders. Folder membership itself lives on the favorite row
 * (`favorites.folderId`, see [FavoriteDao.setFolder]).
 */
@Dao
interface FavoriteFolderDao {
    @Query("SELECT * FROM favorite_folders ORDER BY sortOrder ASC, id ASC")
    fun getAllFolders(): Flow<List<FavoriteFolderEntity>>

    /** One-shot variant for transactions and imports. */
    @Query("SELECT * FROM favorite_folders ORDER BY sortOrder ASC, id ASC")
    suspend fun getAllFoldersOnce(): List<FavoriteFolderEntity>

    @Insert
    suspend fun insertFolder(folder: FavoriteFolderEntity): Long

    @Query("UPDATE favorite_folders SET name = :name WHERE id = :id")
    suspend fun renameFolder(id: Long, name: String)

    @Query("UPDATE favorite_folders SET sortOrder = :sortOrder WHERE id = :id")
    suspend fun updateSortOrder(id: Long, sortOrder: Int)

    /** Returns the current maximum sortOrder, or null if no folders exist. */
    @Query("SELECT MAX(sortOrder) FROM favorite_folders")
    suspend fun getMaxSortOrder(): Int?

    @Query("DELETE FROM favorite_folders WHERE id = :id")
    suspend fun deleteFolderRow(id: Long)

    @Query("UPDATE favorites SET folderId = NULL WHERE folderId = :folderId")
    suspend fun clearFolderFromFavorites(folderId: Long)

    /** Appends a new folder at the end of the folder order and returns its id. */
    @Transaction
    suspend fun createFolder(name: String): Long {
        val nextSortOrder = (getMaxSortOrder() ?: -1) + 1
        return insertFolder(FavoriteFolderEntity(name = name, sortOrder = nextSortOrder))
    }

    /**
     * Deletes the folder. Its favorites are kept and just lose their folder — both steps in
     * one transaction, so no favorite is ever left pointing at a deleted folder.
     */
    @Transaction
    suspend fun deleteFolder(id: Long) {
        clearFolderFromFavorites(id)
        deleteFolderRow(id)
    }

    /** Writes the given order (index = new sortOrder); unknown ids are ignored by SQLite. */
    @Transaction
    suspend fun reorderFolders(folderIds: List<Long>) {
        folderIds.forEachIndexed { index, id -> updateSortOrder(id, index) }
    }
}
