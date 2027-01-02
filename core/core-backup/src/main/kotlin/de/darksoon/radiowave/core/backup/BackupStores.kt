// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup

import de.darksoon.radiowave.core.data.mapper.toCustomEntity
import de.darksoon.radiowave.core.data.mapper.toFavoriteEntity
import de.darksoon.radiowave.core.data.mapper.toRecentEntity
import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.data.repository.SongHistoryRepository
import de.darksoon.radiowave.core.database.dao.FavoriteRows
import de.darksoon.radiowave.core.database.dao.HistoryRows
import de.darksoon.radiowave.core.database.dao.RadioBackupDao
import de.darksoon.radiowave.core.database.dao.StatisticsRows
import de.darksoon.radiowave.core.database.entity.CustomStationEntity
import de.darksoon.radiowave.core.database.entity.FavoriteEntity
import de.darksoon.radiowave.core.database.entity.ListeningDayEntity
import de.darksoon.radiowave.core.database.entity.ListeningSongEntity
import de.darksoon.radiowave.core.database.entity.RecentEntity
import de.darksoon.radiowave.core.database.entity.SongHistoryEntity
import de.darksoon.radiowave.core.model.ProgramReminder
import de.darksoon.radiowave.core.model.SettingsBackupSchema
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.TitleStabilizer
import de.darksoon.radiowave.core.player.reminder.ProgramReminders
import de.darksoon.radiowave.core.podcast.backup.PodcastBackupStore
import kotlinx.coroutines.flow.first

/** How a backup is written into a store. */
enum class RestoreMode {
    /** What is there stays; missing entries are added. */
    MERGE,

    /** What is there goes; the backup takes its place. */
    REPLACE,

    /** Puts back the state before a failed restore. */
    UNDO,
}

/**
 * One place that keeps data of the backup. [write] is atomic on its own and may be repeated with
 * the same [BackupFile] without changing more. Parts that are null in the file stay untouched.
 */
internal interface BackupStore {
    /**
     * [file] with the [sections] kept here filled in; [complete] also beyond what a backup file
     * may hold (for undoing). Throws when something can't be read.
     */
    suspend fun read(file: BackupFile, sections: Set<BackupSection>, complete: Boolean): BackupFile

    /** Returns how many entries did not fit in. */
    suspend fun write(file: BackupFile, mode: RestoreMode): Int
}

private fun limit(inFile: Int, complete: Boolean) = if (complete) Int.MAX_VALUE else inFile

internal class RadioDatabaseStore(private val dao: RadioBackupDao, private val settings: SettingsRepository) : BackupStore {

    override suspend fun read(file: BackupFile, sections: Set<BackupSection>, complete: Boolean): BackupFile = file.copy(
        favorites = if (BackupSection.FAVORITES in sections) dao.readFavorites().toBackup() else file.favorites,
        history = if (BackupSection.HISTORY in sections) {
            dao.readHistory(limit(BackupReader.MAX_HISTORY_SONGS, complete)).toBackup()
        } else {
            file.history
        },
        statistics = if (BackupSection.STATISTICS in sections) {
            dao.readStatistics(limit(BackupReader.MAX_STATISTICS_ROWS, complete)).toBackup(settings.data.first().listeningStatsEnabled)
        } else {
            file.statistics
        },
    )

    override suspend fun write(file: BackupFile, mode: RestoreMode): Int {
        if (file.favorites == null && file.history == null && file.statistics == null) return 0
        dao.restore(
            favorites = file.favorites?.toRows(),
            history = file.history?.toRows(),
            statistics = file.statistics?.toRows(),
            replace = mode != RestoreMode.MERGE,
            maxSongsPerStation = SongHistoryRepository.MAX_ENTRIES_PER_STATION,
        )
        // Merging only ever switches the statistics on: they were part of the choice.
        file.statistics?.let { if (it.enabled || mode != RestoreMode.MERGE) settings.setListeningStatsEnabled(it.enabled) }
        return 0
    }
}

internal class SettingsStore(private val settings: SettingsRepository, private val podcasts: PodcastBackupStore) : BackupStore {

    override suspend fun read(file: BackupFile, sections: Set<BackupSection>, complete: Boolean): BackupFile {
        if (BackupSection.SETTINGS !in sections) return file
        val rules = SettingsBackupSchema.settings
        return file.copy(
            settings = SettingsBackupSchema.write(settings.storedValues(rules.keys), rules),
            podcastSettings = podcasts.readSettings(),
        )
    }

    /** A setting has one value only: also when merging, the one of the backup counts. */
    override suspend fun write(file: BackupFile, mode: RestoreMode): Int {
        file.settings?.let { values ->
            val rules = SettingsBackupSchema.settings
            settings.storeValues(
                SettingsBackupSchema.read(values, rules),
                reset = if (mode == RestoreMode.MERGE) emptySet() else rules.keys,
            )
        }
        file.podcastSettings?.let { podcasts.restoreSettings(it, exact = mode == RestoreMode.UNDO) }
        return 0
    }
}

internal class SavedSongsStore(private val songs: SavedTracksRepository) : BackupStore {

    override suspend fun read(file: BackupFile, sections: Set<BackupSection>, complete: Boolean): BackupFile =
        if (BackupSection.SAVED_SONGS in sections) file.copy(savedTracks = songs.allTracks()) else file

    override suspend fun write(file: BackupFile, mode: RestoreMode): Int {
        val tracks = file.savedTracks ?: return 0
        return (if (mode == RestoreMode.MERGE) songs.merge(tracks) else songs.replaceAll(tracks)).notAdded
    }
}

/** Radio alarm and programme reminders; both are planned with Android again after a change. */
internal class AlarmStore(private val settings: SettingsRepository, private val reminders: ProgramReminders) : BackupStore {

    override suspend fun read(file: BackupFile, sections: Set<BackupSection>, complete: Boolean): BackupFile {
        if (BackupSection.ALARMS !in sections) return file
        val rules = SettingsBackupSchema.alarm
        return file.copy(
            alarm = SettingsBackupSchema.write(settings.storedValues(rules.keys), rules),
            reminders = reminders.reminders.first(),
        )
    }

    override suspend fun write(file: BackupFile, mode: RestoreMode): Int {
        file.alarm?.let { values ->
            // There is one alarm. Merging never changes the one that is set to wake someone.
            val keepsAlarm = mode == RestoreMode.MERGE && settings.data.first().alarmEnabled
            if (!keepsAlarm) {
                val rules = SettingsBackupSchema.alarm
                settings.storeValues(SettingsBackupSchema.read(values, rules), reset = rules.keys)
            }
        }
        file.reminders?.let { restored ->
            reminders.edit { current ->
                if (mode == RestoreMode.MERGE) {
                    // The same reminder made twice (other id) is not added either.
                    fun key(it: ProgramReminder) =
                        listOf(it.stationUuid, it.hour, it.minute, it.days, it.title)
                    val ids = current.mapTo(HashSet()) { it.id }
                    val keys = current.mapTo(HashSet()) { key(it) }
                    current + restored.filter { it.id !in ids && key(it) !in keys }
                } else {
                    restored
                }
            }
        }
        return 0
    }
}

internal class PodcastStore(private val podcasts: PodcastBackupStore) : BackupStore {

    override suspend fun read(file: BackupFile, sections: Set<BackupSection>, complete: Boolean): BackupFile =
        if (BackupSection.PODCASTS in sections) {
            file.copy(podcasts = podcasts.read(limit(BackupReader.MAX_EPISODES, complete)))
        } else {
            file
        }

    override suspend fun write(file: BackupFile, mode: RestoreMode): Int {
        file.podcasts?.let { podcasts.restore(it, replace = mode != RestoreMode.MERGE) }
        return 0
    }
}

internal fun FavoriteRows.toBackup() = BackupFavorites(
    folders = folders,
    stations = favorites.map { it.toStation() },
    stationFolders = folderOf,
    customStations = customStations.map { it.toStation() },
)

internal fun BackupFavorites.toRows() = FavoriteRows(
    folders = folders,
    favorites = stations.map { it.toFavoriteEntity().copy(addedAt = it.addedAt) },
    folderOf = stationFolders,
    customStations = customStations.map { it.toCustomEntity() },
)

private fun HistoryRows.toBackup() = BackupHistory(
    stations = stations.map { BackupRecentStation(it.toStation(), it.lastPlayedAt, it.playCount) },
    songs = songs.map { BackupPlayedSong(it.stationUuid, it.stationName, it.rawTitle, it.artist, it.title, it.playedAt) },
)

private fun BackupHistory.toRows() = HistoryRows(
    stations = stations.map { it.station.toRecentEntity().copy(lastPlayedAt = it.lastPlayedAtMs, playCount = it.playCount) },
    songs = songs.map {
        SongHistoryEntity(
            stationUuid = it.stationUuid,
            stationName = it.stationName,
            rawTitle = it.rawTitle,
            artist = it.artist,
            title = it.title,
            playedAt = it.playedAtMs,
        )
    },
)

private fun StatisticsRows.toBackup(enabled: Boolean) = BackupStatistics(
    enabled = enabled,
    days = days.map { BackupListeningDay(it.day, it.stationUuid, it.stationName, it.listenedMs) },
    songs = songs.map { BackupListeningSong(it.day, it.artist, it.title, it.plays) },
)

private fun BackupStatistics.toRows() = StatisticsRows(
    days = days.map { ListeningDayEntity(it.day, it.stationUuid, it.stationName, it.listenedMs) },
    songs = songs.map {
        ListeningSongEntity(
            day = it.day,
            artistKey = TitleStabilizer.comparisonKey(it.artist),
            titleKey = TitleStabilizer.comparisonKey(it.title),
            artist = it.artist,
            title = it.title,
            plays = it.plays,
        )
    },
)

private fun tagList(tags: String?): List<String> = tags?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

private fun FavoriteEntity.toStation() = Station(
    uuid = stationUuid, name = stationName, streamUrl = streamUrl, homepageUrl = homepageUrl, faviconUrl = faviconUrl,
    country = country, countryCode = countryCode, language = language, tags = tagList(tags), codec = codec,
    bitrate = bitrate, isFavorite = true, addedAt = addedAt,
)

private fun RecentEntity.toStation() = Station(
    uuid = stationUuid, name = stationName, streamUrl = streamUrl, homepageUrl = homepageUrl, faviconUrl = faviconUrl,
    country = country, countryCode = countryCode, language = language, tags = tagList(tags), codec = codec,
    bitrate = bitrate, addedAt = lastPlayedAt,
)

private fun CustomStationEntity.toStation() = Station(
    uuid = uuid, name = name, streamUrl = streamUrl, homepageUrl = homepageUrl, faviconUrl = faviconUrl,
    country = country, tags = listOfNotNull(genre), isCustom = true, addedAt = addedAt,
)
