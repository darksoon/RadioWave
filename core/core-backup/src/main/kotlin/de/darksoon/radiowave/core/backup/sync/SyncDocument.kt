// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import de.darksoon.radiowave.core.model.SavedTrack
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.podcast.backup.BackupEpisodeRef
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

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
    companion object {
        const val CURRENT_VERSION = 1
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

    internal fun hasSameProgress(other: SyncEpisode) =
        positionMs == other.positionMs && played == other.played && updatedAtMs == other.updatedAtMs
}
