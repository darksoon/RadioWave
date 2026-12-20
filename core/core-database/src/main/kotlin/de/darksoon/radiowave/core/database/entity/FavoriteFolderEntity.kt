// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Entity for user-defined favorite folders ("Car", "Work", ...). Favorites point to a
 * folder via [FavoriteEntity.folderId]; there is deliberately no SQL foreign key, so the
 * v4 → v5 migration stays a plain `ADD COLUMN` (SQLite can't add a constraint to an
 * existing table without rebuilding it). Deleting a folder clears the references in the
 * same transaction instead, see FavoriteFolderDao.deleteFolder.
 */
@Entity(tableName = "favorite_folders")
data class FavoriteFolderEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val sortOrder: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
)
