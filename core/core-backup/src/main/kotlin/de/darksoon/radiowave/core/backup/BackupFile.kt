// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup

import de.darksoon.radiowave.core.model.ProgramReminder
import de.darksoon.radiowave.core.model.SavedTrack
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.podcast.backup.BackupPodcastSettings
import de.darksoon.radiowave.core.podcast.backup.BackupPodcasts
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * A full backup as it is written to disk (JSON). Names are part of the format. A part that is not
 * in the file is null and stays untouched by a restore. New optional parts need no new [version];
 * raise it only when an older app would misunderstand the file.
 */
@Serializable
data class BackupFile(
    val kind: String = KIND,
    val version: Int = CURRENT_VERSION,
    val createdAtMs: Long = 0L,
    val appVersion: String = "",
    /** By settings key, see SettingsBackupSchema. */
    val settings: JsonObject? = null,
    val podcastSettings: BackupPodcastSettings? = null,
    /** The radio alarm by settings key. */
    val alarm: JsonObject? = null,
    val reminders: List<ProgramReminder>? = null,
    val favorites: BackupFavorites? = null,
    val savedTracks: List<SavedTrack>? = null,
    val podcasts: BackupPodcasts? = null,
    val history: BackupHistory? = null,
    val statistics: BackupStatistics? = null,
) {
    /** What is in the file, in the order it is shown. */
    val sections: Set<BackupSection>
        get() = buildSet {
            if (favorites != null) add(BackupSection.FAVORITES)
            if (savedTracks != null) add(BackupSection.SAVED_SONGS)
            if (podcasts != null) add(BackupSection.PODCASTS)
            if (alarm != null || reminders != null) add(BackupSection.ALARMS)
            if (settings != null || podcastSettings != null) add(BackupSection.SETTINGS)
            if (history != null) add(BackupSection.HISTORY)
            if (statistics != null) add(BackupSection.STATISTICS)
        }

    /** Only the parts of [chosen]. */
    fun only(chosen: Set<BackupSection>): BackupFile = copy(
        settings = settings.takeIf { BackupSection.SETTINGS in chosen },
        podcastSettings = podcastSettings.takeIf { BackupSection.SETTINGS in chosen },
        alarm = alarm.takeIf { BackupSection.ALARMS in chosen },
        reminders = reminders.takeIf { BackupSection.ALARMS in chosen },
        favorites = favorites.takeIf { BackupSection.FAVORITES in chosen },
        savedTracks = savedTracks.takeIf { BackupSection.SAVED_SONGS in chosen },
        podcasts = podcasts.takeIf { BackupSection.PODCASTS in chosen },
        history = history.takeIf { BackupSection.HISTORY in chosen },
        statistics = statistics.takeIf { BackupSection.STATISTICS in chosen },
    )

    companion object {
        const val KIND = "radiowave-backup"
        const val CURRENT_VERSION = 1
    }
}

/** What the user can choose one by one. */
enum class BackupSection { FAVORITES, SAVED_SONGS, PODCASTS, ALARMS, SETTINGS, HISTORY, STATISTICS }

@Serializable
data class BackupFavorites(
    /** Folder names in display order. */
    val folders: List<String> = emptyList(),
    /** In display order. */
    val stations: List<Station> = emptyList(),
    /** Station uuid → folder name. */
    val stationFolders: Map<String, String> = emptyMap(),
    val customStations: List<Station> = emptyList(),
)

@Serializable
data class BackupHistory(
    val stations: List<BackupRecentStation> = emptyList(),
    val songs: List<BackupPlayedSong> = emptyList(),
)

@Serializable
data class BackupRecentStation(val station: Station, val lastPlayedAtMs: Long, val playCount: Int = 1)

@Serializable
data class BackupPlayedSong(
    val stationUuid: String,
    val stationName: String,
    val rawTitle: String,
    val artist: String? = null,
    val title: String,
    val playedAtMs: Long,
)

@Serializable
data class BackupStatistics(
    val enabled: Boolean = false,
    val days: List<BackupListeningDay> = emptyList(),
    val songs: List<BackupListeningSong> = emptyList(),
)

/** [day] is an epoch day. */
@Serializable
data class BackupListeningDay(val day: Long, val stationUuid: String, val stationName: String, val listenedMs: Long)

@Serializable
data class BackupListeningSong(val day: Long, val artist: String, val title: String, val plays: Int)
