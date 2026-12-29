// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import de.darksoon.radiowave.core.model.FavoriteFolder
import de.darksoon.radiowave.core.model.FavoritesImportOutcome
import de.darksoon.radiowave.core.model.GroupedFavorites
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.flow.Flow

/**
 * Repository interface for favorite operations.
 */
interface FavoriteRepository {
    fun getFavorites(): Flow<List<Station>>
    fun isFavorite(uuid: String): Flow<Boolean>
    suspend fun toggleFavorite(station: Station)

    /**
     * Removes the favorite with [uuid] (no-op when it is not a favorite).
     *
     * Browse uses it to remove every favourite variant of the same station.
     */
    suspend fun removeFavorite(uuid: String)
    suspend fun reorderFavorites(stationIds: List<String>)

    /** Favorite folders in display order. */
    fun getFolders(): Flow<List<FavoriteFolder>>

    /** Folder of every filed favorite: station uuid → folder id (unfiled favorites are absent). */
    fun getFolderAssignments(): Flow<Map<String, Long>>

    /** Favorites (display order) grouped by folder; see [GroupedFavorites.from]. */
    fun getGroupedFavorites(): Flow<GroupedFavorites>

    /**
     * Creates a folder at the end of the folder order and returns its id. The name is
     * normalized with [FavoriteFolder.normalizeName]; a blank name returns null. If a folder
     * with the same name (ignoring case) already exists, its id is returned instead of
     * creating a duplicate.
     */
    suspend fun createFolder(name: String): Long?

    /**
     * Renames a folder. Returns false (and changes nothing) for a blank name or a name
     * another folder already uses (ignoring case).
     */
    suspend fun renameFolder(folderId: Long, name: String): Boolean

    /** Deletes a folder; its favorites are kept and end up without a folder. */
    suspend fun deleteFolder(folderId: Long)

    /** Stores the folder order given by [folderIds] (first = leftmost). */
    suspend fun reorderFolders(folderIds: List<Long>)

    /** Puts the favorite [uuid] into [folderId], or takes it out of any folder (null). */
    suspend fun setFavoriteFolder(uuid: String, folderId: Long?)

    /** Serializes the current favorites (in display order), own stations and saved songs to a FavoritesExport JSON string. */
    suspend fun exportFavorites(): FavoritesBackup

    /**
     * Parses [jsonString] as a favorites export and merges it into the local favorites: existing
     * favorites (matched by [Station.uuid]) are left untouched, stations missing required
     * fields are skipped individually, and everything else is added. Folders from the backup
     * are matched by name (missing ones are created); a newly added favorite goes into its
     * folder, an existing one only if it has no folder yet. The user's own stations are
     * restored as such, whether they were favorites or not. Saved songs are added to the ones
     * already there. Never throws — parse
     * failures are reported via [FavoritesImportOutcome.ParseError].
     */
    suspend fun importFavoritesJson(jsonString: String): FavoritesImportOutcome
}

/** [savedTracksMissing]: the saved songs can't be read and are not part of [json]. */
data class FavoritesBackup(val json: String, val savedTracksMissing: Boolean)
