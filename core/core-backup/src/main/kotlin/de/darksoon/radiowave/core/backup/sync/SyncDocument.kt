// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import de.darksoon.radiowave.core.backup.BackupReader
import de.darksoon.radiowave.core.data.policy.StationInputValidator
import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.model.SavedTrack
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.podcast.backup.BackupEpisodeRef
import de.darksoon.radiowave.core.podcast.data.EpisodeQueue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Everything the devices of a user have in common. Class and field names are part of the format.
 * Raise [CURRENT_VERSION] for every new part: an older app would drop what it does not know, so it
 * has to stop syncing until it is updated.
 */
@Serializable
data class SyncDocument(
    val version: Int = CURRENT_VERSION,
    /** Folder names in display order. */
    val folders: List<String> = emptyList(),
    /** In display order. */
    val favorites: List<SyncFavorite> = emptyList(),
    val customStations: List<Station> = emptyList(),
    /** Newest first. */
    val songs: List<SavedTrack> = emptyList(),
    val podcasts: List<SyncPodcast> = emptyList(),
    val episodes: List<SyncEpisode> = emptyList(),
    val upNext: List<BackupEpisodeRef> = emptyList(),
    /** By settings key, see [SyncSettings]. */
    val settings: Map<String, JsonElement> = emptyMap(),
) {
    /** As much as every device can hold. Checked before anything is merged, and before it is stored. */
    internal fun isWithinLimits(): Boolean =
        favorites.size <= MAX_STATIONS && customStations.size <= MAX_STATIONS && folders.size <= BackupReader.MAX_FOLDERS &&
            songs.size <= SavedTracksRepository.MAX_TRACKS && podcasts.size <= BackupReader.MAX_PODCASTS &&
            episodes.size <= SyncMerge.MAX_EPISODES && upNext.size <= EpisodeQueue.MAX_EPISODES &&
            settings.size <= MAX_SETTINGS && settings.values.all { it is JsonPrimitive }

    companion object {
        const val CURRENT_VERSION = 1
        private const val MAX_STATIONS = StationInputValidator.MAX_IMPORT_ENTRIES
        private const val MAX_SETTINGS = 500
    }
}

/** What is encrypted and stored. [version] is the one of [document], see there. */
@Serializable
internal data class SyncBox(
    val version: Int,
    /**
     * Fingerprints of the blocks before this one, the newest last. The server can't read a block,
     * but it could hand out one of two that were made for the same version: then a device would
     * not find the block it saw last in here.
     */
    val previous: List<String>,
    val document: SyncDocument,
) {
    companion object {
        const val MAX_PREVIOUS = 100
    }
}

@Serializable
data class SyncFavorite(val station: Station, val folder: String? = null)

/** Automatic downloads are not part of it: they depend on the storage of each device. */
@Serializable
data class SyncPodcast(
    val feedUrl: String,
    val title: String,
    val author: String? = null,
    val artworkUrl: String? = null,
    val websiteUrl: String? = null,
)

/** An episode that was heard, marked or lined up. [updatedAtMs] is 0 when it has no progress yet. */
@Serializable
data class SyncEpisode(
    val feedUrl: String,
    val guid: String,
    val title: String,
    val audioUrl: String,
    val mimeType: String? = null,
    val publishedAtMs: Long? = null,
    val durationMs: Long? = null,
    val positionMs: Long = 0L,
    val played: Boolean = false,
    val updatedAtMs: Long = 0L,
) {
    val ref: BackupEpisodeRef get() = BackupEpisodeRef(feedUrl, guid)

    /** Without the time: saving the same position once more is no news. */
    internal fun hasSameProgress(other: SyncEpisode) = positionMs == other.positionMs && played == other.played
}
