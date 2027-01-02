// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import de.darksoon.radiowave.core.database.entity.CustomStationEntity
import de.darksoon.radiowave.core.database.entity.FavoriteEntity
import de.darksoon.radiowave.core.database.entity.FavoriteFolderEntity
import de.darksoon.radiowave.core.database.entity.ListeningDayEntity
import de.darksoon.radiowave.core.database.entity.ListeningSongEntity
import de.darksoon.radiowave.core.database.entity.RecentEntity
import de.darksoon.radiowave.core.database.entity.SongHistoryEntity
import de.darksoon.radiowave.core.model.FavoriteFolder

/** Favorites as a backup keeps them: folders by name, since ids only mean something on one device. */
class FavoriteRows(
    val folders: List<String>,
    val favorites: List<FavoriteEntity>,
    /** Station uuid → folder name. */
    val folderOf: Map<String, String>,
    val customStations: List<CustomStationEntity>,
)

class HistoryRows(val stations: List<RecentEntity>, val songs: List<SongHistoryEntity>)

class StatisticsRows(val days: List<ListeningDayEntity>, val songs: List<ListeningSongEntity>)

/** Reads and restores everything of the radio database that belongs into a full backup. */
@Dao
abstract class RadioBackupDao {

    @Transaction
    open suspend fun readFavorites(): FavoriteRows {
        val folders = folders()
        val nameById = folders.associate { it.id to it.name }
        val favorites = favorites()
        return FavoriteRows(
            folders = folders.map { it.name },
            favorites = favorites,
            folderOf = favorites.mapNotNull { favorite ->
                favorite.folderId?.let(nameById::get)?.let { favorite.stationUuid to it }
            }.toMap(),
            customStations = customStations(),
        )
    }

    @Transaction
    open suspend fun readHistory(maxSongs: Int): HistoryRows = HistoryRows(recentStations(), songHistory(maxSongs))

    @Transaction
    open suspend fun readStatistics(maxSongs: Int): StatisticsRows = StatisticsRows(listeningDays(), listeningSongs(maxSongs))

    /**
     * Restores the given parts in one transaction: all of it or nothing. With [replace] a part is
     * emptied first; otherwise what is there stays and only missing entries are added. Doing the
     * same again changes nothing.
     */
    @Transaction
    open suspend fun restore(
        favorites: FavoriteRows?,
        history: HistoryRows?,
        statistics: StatisticsRows?,
        replace: Boolean,
        maxSongsPerStation: Int,
    ) {
        favorites?.let { restoreFavorites(it, replace) }
        history?.let { restoreHistory(it, replace, maxSongsPerStation) }
        statistics?.let { restoreStatistics(it, replace) }
    }

    private suspend fun restoreFavorites(rows: FavoriteRows, replace: Boolean) {
        if (replace) {
            deleteFavorites()
            deleteFolders()
            deleteCustomStations()
        }
        val folderIds = HashMap<String, Long>()
        val existingFolders = folders()
        existingFolders.forEach { folderIds[FavoriteFolder.nameKey(it.name)] = it.id }
        var folderOrder = (existingFolders.maxOfOrNull { it.sortOrder } ?: -1) + 1
        for (name in rows.folders + rows.folderOf.values) {
            val key = FavoriteFolder.nameKey(name)
            if (key !in folderIds) folderIds[key] = insertFolder(FavoriteFolderEntity(name = name, sortOrder = folderOrder++))
        }
        rows.customStations.forEach { insertCustomStation(it) }

        val existing = favorites().associateBy { it.stationUuid }
        var order = (existing.values.maxOfOrNull { it.sortOrder } ?: -1) + 1
        for (favorite in rows.favorites) {
            val folderId = rows.folderOf[favorite.stationUuid]?.let { folderIds[FavoriteFolder.nameKey(it)] }
            if (favorite.stationUuid !in existing) {
                insertFavorite(favorite.copy(sortOrder = order++, folderId = folderId))
            } else if (folderId != null) {
                // One the user has filed already is never moved.
                setFolderIfUnfiled(favorite.stationUuid, folderId)
            }
        }
    }

    /**
     * Turns the favorites into what [transform] makes of them, in one transaction: nothing can
     * change in between. Only rows that differ are written. Returns what was there and what is now.
     */
    @Transaction
    open suspend fun updateFavorites(transform: (FavoriteRows) -> FavoriteRows): Pair<FavoriteRows, FavoriteRows> {
        val before = readFavorites()
        val target = transform(before)

        val folders = folders().associateByTo(HashMap()) { FavoriteFolder.nameKey(it.name) }
        val names = (target.folders + target.folderOf.values).distinctBy { FavoriteFolder.nameKey(it) }
        val kept = names.mapTo(HashSet()) { FavoriteFolder.nameKey(it) }
        folders.filterKeys { it !in kept }.values.forEach { deleteFolder(it.id) }
        val folderIds = names.withIndex().associate { (index, name) ->
            val key = FavoriteFolder.nameKey(name)
            val current = folders[key]
            if (current != null && (current.name != name || current.sortOrder != index)) updateFolder(current.id, name, index)
            key to (current?.id ?: insertFolder(FavoriteFolderEntity(name = name, sortOrder = index)))
        }

        val favorites = favorites().associateBy { it.stationUuid }
        val favoriteIds = target.favorites.mapTo(HashSet()) { it.stationUuid }
        favorites.keys.filter { it !in favoriteIds }.forEach { deleteFavorite(it) }
        target.favorites.forEachIndexed { index, favorite ->
            val folderId = target.folderOf[favorite.stationUuid]?.let { folderIds[FavoriteFolder.nameKey(it)] }
            val row = favorite.copy(sortOrder = index, folderId = folderId)
            if (row != favorites[row.stationUuid]) putFavorite(row)
        }

        val custom = customStations().associateBy { it.uuid }
        val customIds = target.customStations.mapTo(HashSet()) { it.uuid }
        custom.keys.filter { it !in customIds }.forEach { deleteCustomStation(it) }
        target.customStations.forEach { if (it != custom[it.uuid]) putCustomStation(it) }
        return before to readFavorites()
    }

    private suspend fun restoreHistory(rows: HistoryRows, replace: Boolean, maxSongsPerStation: Int) {
        if (replace) {
            deleteRecentStations()
            deleteSongHistory()
        }
        val recent = recentStations().associateBy { it.stationUuid }
        for (station in rows.stations) {
            val current = recent[station.stationUuid]
            val newer = if (current == null || station.lastPlayedAt > current.lastPlayedAt) station else current
            insertRecentStation(newer.copy(playCount = maxOf(station.playCount, current?.playCount ?: 0)))
        }
        val known = songHistory(Int.MAX_VALUE).mapTo(HashSet()) { Triple(it.stationUuid, it.playedAt, it.title) }
        for (song in rows.songs) {
            if (known.add(Triple(song.stationUuid, song.playedAt, song.title))) insertSong(song.copy(id = 0))
        }
        rows.songs.map { it.stationUuid }.distinct().forEach { trimSongs(it, maxSongsPerStation) }
    }

    /** The larger value wins: the same backup read twice must not count twice. */
    private suspend fun restoreStatistics(rows: StatisticsRows, replace: Boolean) {
        if (replace) {
            deleteListeningDays()
            deleteListeningSongs()
        }
        val days = listeningDays().associateByTo(HashMap()) { it.day to it.stationUuid }
        for (row in rows.days) {
            val key = row.day to row.stationUuid
            if (row.listenedMs > (days[key]?.listenedMs ?: 0L)) {
                days[key] = row
                insertListeningDay(row)
            }
        }
        val songs = listeningSongs(Int.MAX_VALUE).associateByTo(HashMap()) { Triple(it.day, it.artistKey, it.titleKey) }
        for (row in rows.songs) {
            val key = Triple(row.day, row.artistKey, row.titleKey)
            if (row.plays > (songs[key]?.plays ?: 0)) {
                songs[key] = row
                insertListeningSong(row)
            }
        }
    }

    @Query("SELECT * FROM favorites ORDER BY sortOrder ASC, addedAt DESC")
    protected abstract suspend fun favorites(): List<FavoriteEntity>

    @Query("SELECT * FROM favorite_folders ORDER BY sortOrder ASC, id ASC")
    protected abstract suspend fun folders(): List<FavoriteFolderEntity>

    @Query("SELECT * FROM custom_stations ORDER BY addedAt DESC")
    protected abstract suspend fun customStations(): List<CustomStationEntity>

    @Query("SELECT * FROM recent_stations ORDER BY lastPlayedAt DESC")
    protected abstract suspend fun recentStations(): List<RecentEntity>

    @Query("SELECT * FROM song_history ORDER BY playedAt DESC, id DESC LIMIT :limit")
    protected abstract suspend fun songHistory(limit: Int): List<SongHistoryEntity>

    @Query("SELECT * FROM listening_days ORDER BY day DESC")
    protected abstract suspend fun listeningDays(): List<ListeningDayEntity>

    @Query("SELECT * FROM listening_songs ORDER BY day DESC LIMIT :limit")
    protected abstract suspend fun listeningSongs(limit: Int): List<ListeningSongEntity>

    @Insert
    protected abstract suspend fun insertFolder(folder: FavoriteFolderEntity): Long

    @Query("UPDATE favorite_folders SET name = :name, sortOrder = :sortOrder WHERE id = :id")
    protected abstract suspend fun updateFolder(id: Long, name: String, sortOrder: Int)

    @Query("DELETE FROM favorite_folders WHERE id = :id")
    protected abstract suspend fun deleteFolder(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun putFavorite(favorite: FavoriteEntity)

    @Query("DELETE FROM favorites WHERE stationUuid = :uuid")
    protected abstract suspend fun deleteFavorite(uuid: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun putCustomStation(station: CustomStationEntity)

    @Query("DELETE FROM custom_stations WHERE uuid = :uuid")
    protected abstract suspend fun deleteCustomStation(uuid: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertFavorite(favorite: FavoriteEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertCustomStation(station: CustomStationEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertRecentStation(station: RecentEntity)

    @Insert
    protected abstract suspend fun insertSong(song: SongHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertListeningDay(row: ListeningDayEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    protected abstract suspend fun insertListeningSong(row: ListeningSongEntity)

    @Query("UPDATE favorites SET folderId = :folderId WHERE stationUuid = :uuid AND folderId IS NULL")
    protected abstract suspend fun setFolderIfUnfiled(uuid: String, folderId: Long)

    @Query(
        "DELETE FROM song_history WHERE stationUuid = :stationUuid AND id NOT IN (" +
            "SELECT id FROM song_history WHERE stationUuid = :stationUuid " +
            "ORDER BY playedAt DESC, id DESC LIMIT :keep)",
    )
    protected abstract suspend fun trimSongs(stationUuid: String, keep: Int)

    @Query("DELETE FROM favorites")
    protected abstract suspend fun deleteFavorites()

    @Query("DELETE FROM favorite_folders")
    protected abstract suspend fun deleteFolders()

    @Query("DELETE FROM custom_stations")
    protected abstract suspend fun deleteCustomStations()

    @Query("DELETE FROM recent_stations")
    protected abstract suspend fun deleteRecentStations()

    @Query("DELETE FROM song_history")
    protected abstract suspend fun deleteSongHistory()

    @Query("DELETE FROM listening_days")
    protected abstract suspend fun deleteListeningDays()

    @Query("DELETE FROM listening_songs")
    protected abstract suspend fun deleteListeningSongs()
}
