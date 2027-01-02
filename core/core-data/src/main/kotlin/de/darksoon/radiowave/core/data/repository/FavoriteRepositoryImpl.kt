// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import de.darksoon.radiowave.core.data.mapper.cleanStationName
import de.darksoon.radiowave.core.data.mapper.toCustomEntity
import de.darksoon.radiowave.core.data.mapper.toDomain
import de.darksoon.radiowave.core.data.mapper.toFavoriteEntity
import de.darksoon.radiowave.core.data.policy.StationInputValidator
import de.darksoon.radiowave.core.database.dao.CustomStationDao
import de.darksoon.radiowave.core.database.dao.FavoriteDao
import de.darksoon.radiowave.core.database.dao.FavoriteFolderDao
import de.darksoon.radiowave.core.database.entity.CustomStationEntity
import de.darksoon.radiowave.core.database.entity.FavoriteEntity
import de.darksoon.radiowave.core.database.entity.FavoriteFolderEntity
import de.darksoon.radiowave.core.model.FavoriteFolder
import de.darksoon.radiowave.core.model.FavoritesExport
import de.darksoon.radiowave.core.model.FavoritesExportFolder
import de.darksoon.radiowave.core.model.FavoritesImportOutcome
import de.darksoon.radiowave.core.model.GroupedFavorites
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FavoriteRepositoryImpl @Inject constructor(
    private val favoriteDao: FavoriteDao,
    private val customStationDao: CustomStationDao,
    private val favoriteFolderDao: FavoriteFolderDao,
    private val json: Json,
    private val savedTracks: SavedTracksBackup,
) : FavoriteRepository {

    override fun getFavorites(): Flow<List<Station>> {
        return combine(
            favoriteDao.getAllFavorites(),
            customStationDao.getAllCustomStations(),
        ) { favorites, customStations ->
            favoritesToStations(favorites, customStations)
        }
    }

    override fun getFolders(): Flow<List<FavoriteFolder>> {
        return favoriteFolderDao.getAllFolders().map { folders -> folders.map { it.toFolderModel() } }
    }

    override fun getFolderAssignments(): Flow<Map<String, Long>> {
        return favoriteDao.getAllFavorites().map { favorites -> favorites.folderAssignments() }
    }

    override fun getGroupedFavorites(): Flow<GroupedFavorites> {
        return combine(
            favoriteDao.getAllFavorites(),
            customStationDao.getAllCustomStations(),
            favoriteFolderDao.getAllFolders(),
        ) { favorites, customStations, folders ->
            GroupedFavorites.from(
                favorites = favoritesToStations(favorites, customStations),
                folders = folders.map { it.toFolderModel() },
                assignments = favorites.folderAssignments(),
            )
        }
    }

    override suspend fun createFolder(name: String): Long? {
        val normalized = FavoriteFolder.normalizeName(name) ?: return null
        favoriteFolderDao.getAllFoldersOnce()
            .firstOrNull { FavoriteFolder.nameKey(it.name) == FavoriteFolder.nameKey(normalized) }
            ?.let { return it.id }
        return favoriteFolderDao.createFolder(normalized)
    }

    override suspend fun renameFolder(folderId: Long, name: String): Boolean {
        val normalized = FavoriteFolder.normalizeName(name) ?: return false
        val folders = favoriteFolderDao.getAllFoldersOnce()
        if (folders.none { it.id == folderId }) return false
        val clash = folders.any { it.id != folderId && FavoriteFolder.nameKey(it.name) == FavoriteFolder.nameKey(normalized) }
        if (clash) return false
        favoriteFolderDao.renameFolder(folderId, normalized)
        return true
    }

    override suspend fun deleteFolder(folderId: Long) {
        favoriteFolderDao.deleteFolder(folderId)
    }

    override suspend fun reorderFolders(folderIds: List<Long>) {
        favoriteFolderDao.reorderFolders(folderIds.distinct())
    }

    override suspend fun setFavoriteFolder(uuid: String, folderId: Long?) {
        // A folder deleted meanwhile (e.g. a dialog left open while it was removed): keep the
        // favorite where it is rather than storing a dangling id.
        if (folderId != null && favoriteFolderDao.getAllFoldersOnce().none { it.id == folderId }) return
        favoriteDao.setFolder(uuid, folderId)
    }

    private fun favoritesToStations(
        favorites: List<FavoriteEntity>,
        customStations: List<CustomStationEntity>,
    ): List<Station> {
        return favorites.mapNotNull { favorite ->
            // Try to find in custom stations first
            customStations.find { it.uuid == favorite.stationUuid }
                ?.toDomain()
                ?.copy(isFavorite = true)
                ?: run {
                    Station(
                        uuid = favorite.stationUuid,
                        name = cleanStationName(favorite.stationName),
                        streamUrl = favorite.streamUrl,
                        homepageUrl = favorite.homepageUrl,
                        faviconUrl = favorite.faviconUrl,
                        country = favorite.country,
                        countryCode = favorite.countryCode,
                        language = favorite.language,
                        tags = favorite.tags
                            ?.split(",")
                            ?.map { tag -> tag.trim() }
                            ?.filter { tag -> tag.isNotEmpty() }
                            ?: emptyList(),
                        codec = favorite.codec,
                        bitrate = favorite.bitrate,
                        isFavorite = true,
                        addedAt = favorite.addedAt,
                    )
                }
        }
    }

    override fun isFavorite(uuid: String): Flow<Boolean> {
        return favoriteDao.isFavorite(uuid)
    }

    override suspend fun toggleFavorite(station: Station) {
        // Delegated to a single @Transaction-wrapped DAO call so the check-then-act can't
        // race with a concurrent toggle of the same station (see FavoriteDao.toggleFavorite).
        favoriteDao.toggleFavorite(station.toFavoriteEntity())
    }

    override suspend fun removeFavorite(uuid: String) {
        favoriteDao.deleteByUuid(uuid)
    }

    override suspend fun reorderFavorites(stationIds: List<String>) {
        // Only the sortOrder column, in one transaction: a folder change (or removal) racing
        // with the reorder is never overwritten by a stale copy of the row.
        favoriteDao.updateSortOrders(stationIds)
    }

    override suspend fun exportFavorites(): FavoritesBackup {
        val favoriteEntities = favoriteDao.getAllFavorites().firstOrNull().orEmpty()
        val customStations = customStationDao.getAllCustomStations().firstOrNull().orEmpty()
        val folders = favoriteFolderDao.getAllFoldersOnce()
        val folderNameById = folders.associate { it.id to it.name }
        // An unreadable song list must not prevent the backup of the favorites.
        val songs = savedTracksOr(null) { savedTracks.allTracks() }
        val export = FavoritesExport(
            exportedAt = System.currentTimeMillis(),
            stations = favoritesToStations(favoriteEntities, customStations),
            folders = folders.map { FavoritesExportFolder(name = it.name) },
            stationFolders = favoriteEntities
                .mapNotNull { favorite ->
                    favorite.folderId
                        ?.let(folderNameById::get)
                        ?.let { name -> favorite.stationUuid to name }
                }
                .toMap(),
            savedTracks = songs.orEmpty(),
            customStations = customStations.map { it.toDomain() },
        )
        return FavoritesBackup(
            json = json.encodeToString(FavoritesExport.serializer(), export),
            savedTracksMissing = songs == null,
        )
    }

    override suspend fun importFavoritesJson(jsonString: String): FavoritesImportOutcome {
        // Callers read the file with StationInputValidator.readBoundedText; this is the
        // backstop for any other caller (UTF-8 is at least one byte per char).
        if (jsonString.length > StationInputValidator.MAX_IMPORT_BYTES) {
            return FavoritesImportOutcome.ParseError
        }
        val export = try {
            json.decodeFromString(FavoritesExport.serializer(), jsonString)
        } catch (_: SerializationException) {
            return FavoritesImportOutcome.ParseError
        } catch (_: IllegalArgumentException) {
            return FavoritesImportOutcome.ParseError
        } catch (_: StackOverflowError) {
            // Lists nested thousands of levels deep: the JSON reader has no limit for them.
            return FavoritesImportOutcome.ParseError
        }

        if (export.version > FavoritesExport.CURRENT_VERSION) {
            return FavoritesImportOutcome.UnsupportedVersion(export.version)
        }

        val folderIdsByName = favoriteFolderDao.getAllFoldersOnce()
            .associateTo(HashMap<String, Long>()) { FavoriteFolder.nameKey(it.name) to it.id }
        var foldersCreated = 0
        // Folder list first (keeps the backup's folder order, includes empty folders), then
        // any name only referenced by a station. Capped like the station list.
        val folderNames = (export.folders.map { it.name } + export.stationFolders.values)
            .mapNotNull { FavoriteFolder.normalizeName(it) }
            .distinctBy { FavoriteFolder.nameKey(it) }
            .take(MAX_IMPORT_FOLDERS)
        for (name in folderNames) {
            if (FavoriteFolder.nameKey(name) !in folderIdsByName) {
                folderIdsByName[FavoriteFolder.nameKey(name)] = favoriteFolderDao.createFolder(name)
                foldersCreated++
            }
        }

        var imported = 0
        var skippedExisting = 0
        // Entries beyond the cap count as skipped so the result still adds up.
        var skippedInvalid = (export.stations.size - StationInputValidator.MAX_IMPORT_ENTRIES).coerceAtLeast(0)
        var skippedBlocked = 0
        for (station in export.stations.take(StationInputValidator.MAX_IMPORT_ENTRIES)) {
            // Same gate as the manual "add custom station" flow and the playlist import:
            // http(s) URL with a host, length limits, content-policy blocklist. Bad
            // entries are skipped individually rather than failing the whole import.
            val valid = when (val result = StationInputValidator.validate(station)) {
                is StationInputValidator.Result.Valid -> result.station
                StationInputValidator.Result.Invalid -> {
                    skippedInvalid++
                    continue
                }
                StationInputValidator.Result.Blocked -> {
                    skippedInvalid++
                    skippedBlocked++
                    continue
                }
            }
            val added = favoriteDao.addFavoriteIfAbsent(valid.toFavoriteEntity())
            if (added) imported++ else skippedExisting++
            val folderId = export.stationFolders[station.uuid]
                ?.let { FavoriteFolder.normalizeName(it) }
                ?.let { folderIdsByName[FavoriteFolder.nameKey(it)] }
            if (folderId != null) {
                // A new favorite goes into its folder; an existing one only if the user
                // hasn't filed it somewhere already (a restore never moves favorites).
                if (added) {
                    favoriteDao.setFolder(valid.uuid, folderId)
                } else {
                    favoriteDao.setFolderIfUnfiled(valid.uuid, folderId)
                }
            }
        }
        val customStationsAdded = importCustomStations(export)
        val readableSongs = export.savedTracks.filterNotNull()
        val brokenSongs = export.savedTracks.size - readableSongs.size
        val songs = if (readableSongs.isEmpty()) {
            SavedTracksBackup.MergeResult(added = 0, notAdded = 0)
        } else {
            savedTracksOr(SavedTracksBackup.MergeResult(added = 0, notAdded = readableSongs.size)) {
                savedTracks.merge(readableSongs)
            }
        }
        return FavoritesImportOutcome.Success(
            imported = imported,
            skippedExisting = skippedExisting,
            skippedInvalid = skippedInvalid,
            skippedBlocked = skippedBlocked,
            foldersCreated = foldersCreated,
            savedTracksAdded = songs.added,
            savedTracksNotAdded = songs.notAdded + brokenSongs,
            customStationsAdded = customStationsAdded,
        )
    }

    /**
     * Adds the backup's own stations that are not there yet and returns their number. Older
     * backups only know the favorites among them. Rejected entries are left out silently.
     */
    private suspend fun importCustomStations(export: FavoritesExport): Int {
        val existing = customStationDao.getAllCustomStations().firstOrNull().orEmpty()
        val uuids = existing.mapTo(HashSet()) { it.uuid }
        val urls = existing.mapTo(HashSet()) { it.streamUrl }
        var added = 0
        (export.customStations + export.stations.filter { it.isCustom })
            // Only ids this app made up itself: an own station replaces the details of a
            // favorite with the same id, which must not happen to one from the directory.
            .filter { it.uuid.startsWith(CUSTOM_UUID_PREFIX) }
            .take(StationInputValidator.MAX_IMPORT_ENTRIES)
            .forEach { entry ->
                val station = (StationInputValidator.validate(entry) as? StationInputValidator.Result.Valid)
                    ?.station
                    ?: return@forEach
                if (station.uuid in uuids || station.streamUrl in urls) return@forEach
                customStationDao.insertCustomStation(station.toCustomEntity())
                uuids += station.uuid
                urls += station.streamUrl
                added++
            }
        return added
    }

    private suspend fun <T> savedTracksOr(fallback: T, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        fallback
    }

    private companion object {
        const val CUSTOM_UUID_PREFIX = "custom-"

        /** Upper bound for folders created by one import (a real backup has a handful). */
        const val MAX_IMPORT_FOLDERS = 100
    }
}

private fun FavoriteFolderEntity.toFolderModel(): FavoriteFolder =
    FavoriteFolder(id = id, name = name, sortOrder = sortOrder)

private fun List<FavoriteEntity>.folderAssignments(): Map<String, Long> =
    mapNotNull { favorite -> favorite.folderId?.let { favorite.stationUuid to it } }.toMap()
