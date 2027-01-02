// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import kotlinx.serialization.Serializable

/**
 * On-disk JSON shape for a user-triggered favorites backup (see "Favorites export/import"
 * in the roadmap). Wrapping the station list in an envelope (rather than serializing a bare
 * `List<Station>`) gives us [version] as headroom for future format changes without breaking
 * older exports — see [FavoritesImportOutcome.UnsupportedVersion].
 */
@Serializable
data class FavoritesExport(
    val version: Int = CURRENT_VERSION,
    val exportedAt: Long,
    val stations: List<Station>,
    /**
     * Favorite folders in display order. Optional, added without bumping [version]: older
     * app versions ignore the unknown key and still import the stations, older backups
     * simply have no folders.
     */
    val folders: List<FavoritesExportFolder> = emptyList(),
    /** Station uuid → folder name (see [FavoritesExportFolder.name]); unfiled stations are absent. */
    val stationFolders: Map<String, String> = emptyMap(),
    /**
     * Saved songs, newest first. Optional like [folders]: older app versions ignore the key,
     * older backups have none. Null stands for an entry that could not be read: one broken song
     * must not make the favorites unusable.
     */
    @Serializable(with = SavedTracksBackupSerializer::class)
    val savedTracks: List<SavedTrack?> = emptyList(),
    /**
     * All of the user's own stations, favorites or not. Optional like [folders]: older app
     * versions ignore the key; in older backups only the favorites among them are known
     * (entries of [stations] with [Station.isCustom]).
     */
    val customStations: List<Station> = emptyList(),
) {
    companion object {
        const val CURRENT_VERSION = 1
    }
}

/**
 * A favorite folder inside a [FavoritesExport]. Folders are matched by name on import
 * (database ids are device-local and meaningless in a backup).
 */
@Serializable
data class FavoritesExportFolder(
    val name: String,
)

/**
 * Result of merging an imported [FavoritesExport] into the local favorites — reported back
 * to the user so they know exactly what happened, without exposing DB/JSON internals.
 */
sealed interface FavoritesImportOutcome {
    data class Success(
        val imported: Int,
        val skippedExisting: Int,
        /** Every entry rejected by validation, including the [skippedBlocked] ones. */
        val skippedInvalid: Int,
        /** Subset of [skippedInvalid] rejected by the content-policy blocklist. */
        val skippedBlocked: Int = 0,
        /** Folders from the backup that did not exist yet and were created. */
        val foldersCreated: Int = 0,
        /** Saved songs from the backup that were not in the list yet. */
        val savedTracksAdded: Int = 0,
        /** Saved songs that could not be added: broken in the file, the list is full or can't be read. */
        val savedTracksNotAdded: Int = 0,
        /** The user's own stations from the backup that did not exist yet. */
        val customStationsAdded: Int = 0,
    ) : FavoritesImportOutcome

    /** The file didn't parse as a [FavoritesExport] at all (corrupt/foreign JSON). */
    data object ParseError : FavoritesImportOutcome

    /** Parsed fine, but declares a newer format version than this app understands. */
    data class UnsupportedVersion(val version: Int) : FavoritesImportOutcome
}
