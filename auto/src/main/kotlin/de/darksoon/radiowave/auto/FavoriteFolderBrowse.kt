// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.model.FavoriteFolder
import de.darksoon.radiowave.core.model.GroupedFavorites
import de.darksoon.radiowave.core.model.Station

/**
 * Shape of the Android Auto "Favorites" node once favorite folders exist.
 *
 * Without folders that contain stations, the node stays exactly as before: a flat list of
 * all favorites. Otherwise it lists one browsable entry per non-empty folder (in folder
 * order), followed by the favorites that are in no folder. Empty folders are left out —
 * an entry that opens an empty list is useless while driving.
 */
internal object FavoriteFolderBrowse {

    sealed interface Entry {
        data class Folder(val folder: FavoriteFolder, val stationCount: Int) : Entry
        data class StationEntry(val station: Station) : Entry
    }

    fun favoritesEntries(grouped: GroupedFavorites, maxChildren: Int): List<Entry> {
        val nonEmptyFolders = grouped.folders.filter { it.stations.isNotEmpty() }
        val folderEntries: List<Entry> = nonEmptyFolders.map { Entry.Folder(it.folder, it.stations.size) }
        val stationEntries: List<Entry> = grouped.unfiled.map { Entry.StationEntry(it) }
        return (folderEntries + stationEntries).take(maxChildren)
    }

    /** Stations of one folder, or null when the folder no longer exists. */
    fun folderStations(grouped: GroupedFavorites, folderId: Long, maxChildren: Int): List<Station>? =
        grouped.folders.firstOrNull { it.folder.id == folderId }?.stations?.take(maxChildren)

    /**
     * Prev/next queue for a favorite started in the car: the group it is shown in (its
     * folder, or the unfiled favorites), so skipping stays inside "Car" instead of jumping
     * through every favorite. Without folders — or for a station that is no favorite —
     * returns null and the caller keeps its usual queue.
     */
    fun queueFor(grouped: GroupedFavorites, station: Station): List<Station>? {
        if (grouped.folders.none { it.stations.isNotEmpty() }) return null
        fun List<Station>.containsStation() = any { it.uuid == station.uuid || it.streamUrl == station.streamUrl }
        grouped.folders.firstOrNull { it.stations.containsStation() }?.let { return it.stations }
        return grouped.unfiled.takeIf { it.containsStation() }
    }

    /** Media id of a folder node below "Favorites"; [parseFolderId] reverses it. */
    fun folderMediaId(folderId: Long): String = "$FOLDER_PREFIX$folderId"

    fun parseFolderId(mediaId: String): Long? =
        mediaId.takeIf { it.startsWith(FOLDER_PREFIX) }?.removePrefix(FOLDER_PREFIX)?.toLongOrNull()

    const val FOLDER_PREFIX = "favorite_folder:"
}
