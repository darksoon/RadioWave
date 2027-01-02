// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup

import de.darksoon.radiowave.core.data.policy.StationInputValidator
import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.data.repository.SongHistoryRepository
import de.darksoon.radiowave.core.model.AlarmSchedule
import de.darksoon.radiowave.core.model.AppSettings
import de.darksoon.radiowave.core.model.FavoriteFolder
import de.darksoon.radiowave.core.model.FavoritesExport
import de.darksoon.radiowave.core.model.ProgramReminder
import de.darksoon.radiowave.core.model.SavedTrack
import de.darksoon.radiowave.core.model.SettingsBackupSchema
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.podcast.backup.BackupEpisode
import de.darksoon.radiowave.core.podcast.backup.BackupEpisodeRef
import de.darksoon.radiowave.core.podcast.backup.BackupPodcast
import de.darksoon.radiowave.core.podcast.backup.BackupPodcastSettings
import de.darksoon.radiowave.core.podcast.backup.BackupPodcasts
import de.darksoon.radiowave.core.podcast.data.EpisodeQueue
import de.darksoon.radiowave.core.podcast.data.FeedUrls
import de.darksoon.radiowave.core.podcast.download.CleanupRules
import de.darksoon.radiowave.core.podcast.playback.PodcastPlayer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit

sealed interface BackupReadResult {
    /**
     * Checked and ready to be restored. [skipped]: entries left out because they are broken, not
     * allowed or beyond the limits. [favoritesOnly]: a favorites backup, as older versions write it.
     */
    data class Ready(val contents: BackupFile, val skipped: Int, val favoritesOnly: Boolean) : BackupReadResult

    /** No backup of this app, or cut off or damaged. */
    data object NotABackup : BackupReadResult

    /** Written by a newer version that this one does not understand. */
    data object NewerVersion : BackupReadResult

    data object TooLarge : BackupReadResult

    /** The file could not be opened. */
    data object Unreadable : BackupReadResult
}

/**
 * Reads a backup file, which may come from anywhere: size, structure and every single entry are
 * checked before anything is offered for restoring. Addresses pass the same checks as typed ones
 * ([StationInputValidator], [FeedUrls]). Unknown keys are ignored.
 */
class BackupReader(
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    @Serializable
    private class Header(val kind: String? = null, val version: Int? = null, val stations: JsonArray? = null)

    fun read(input: InputStream): BackupReadResult {
        val bytes = readBounded(input, MAX_BYTES) ?: return BackupReadResult.TooLarge
        return read(bytes.toString(Charsets.UTF_8))
    }

    fun read(text: String): BackupReadResult {
        if (text.length > MAX_BYTES) return BackupReadResult.TooLarge
        return try {
            parse(text.removePrefix("\uFEFF"))
        } catch (_: IllegalArgumentException) {
            // SerializationException is one of these.
            BackupReadResult.NotABackup
        } catch (_: OutOfMemoryError) {
            BackupReadResult.TooLarge
        } catch (_: StackOverflowError) {
            BackupReadResult.NotABackup
        }
    }

    private fun parse(text: String): BackupReadResult {
        val header = JSON.decodeFromString(Header.serializer(), text)
        return when (header.kind) {
            BackupFile.KIND -> when {
                header.version == null || header.version < 1 -> BackupReadResult.NotABackup
                header.version > BackupFile.CURRENT_VERSION -> BackupReadResult.NewerVersion
                else -> check(JSON.decodeFromString(BackupFile.serializer(), text), favoritesOnly = false)
            }
            // Favorites backup of any version since 1.0: recognised by its station list. The app
            // never wrote the number of the first format into it.
            null -> when {
                header.stations == null -> BackupReadResult.NotABackup
                (header.version ?: 1) > FavoritesExport.CURRENT_VERSION -> BackupReadResult.NewerVersion
                else -> readFavoritesBackup(JSON.decodeFromString(FavoritesExport.serializer(), text))
            }
            else -> BackupReadResult.NotABackup
        }
    }

    private fun readFavoritesBackup(export: FavoritesExport): BackupReadResult {
        val songs = export.savedTracks.filterNotNull()
        val file = BackupFile(
            createdAtMs = export.exportedAt,
            favorites = BackupFavorites(
                folders = export.folders.map { it.name },
                stations = export.stations,
                stationFolders = export.stationFolders,
                customStations = export.stations.filter { it.isCustom },
            ),
            savedTracks = songs.takeIf { export.savedTracks.isNotEmpty() },
        )
        val result = check(file, favoritesOnly = true)
        return result.copy(skipped = result.skipped + export.savedTracks.size - songs.size)
    }

    /** The same checks for contents that come from another device. */
    internal fun checked(file: BackupFile): BackupFile = check(file, favoritesOnly = false).contents

    private var skipped = 0

    private fun check(file: BackupFile, favoritesOnly: Boolean): BackupReadResult.Ready {
        skipped = 0
        val createdAt = file.createdAtMs.coerceIn(0L, now())
        val contents = BackupFile(
            createdAtMs = createdAt,
            appVersion = clean(file.appVersion, 40).orEmpty(),
            settings = file.settings?.let { SettingsBackupSchema.keepAllowed(it, SettingsBackupSchema.settings) },
            podcastSettings = file.podcastSettings?.let(::podcastSettings),
            alarm = file.alarm?.let { alarm(it, createdAt) },
            reminders = file.reminders?.let(::reminders),
            favorites = file.favorites?.let(::favorites),
            savedTracks = file.savedTracks?.let(::savedTracks),
            podcasts = file.podcasts?.let(::podcasts),
            history = file.history?.let(::history),
            statistics = file.statistics?.let(::statistics),
        )
        return BackupReadResult.Ready(contents, skipped, favoritesOnly)
    }

    /** Keeps what [transform] returns, at most [max] entries; counts the others. */
    private fun <T, R : Any> List<T>.keepValid(max: Int, key: ((R) -> Any)? = null, transform: (T) -> R?): List<R> {
        val seen = HashSet<Any>()
        val kept = ArrayList<R>()
        for (entry in this) {
            if (kept.size >= max) break
            val valid = transform(entry) ?: continue
            if (key == null || seen.add(key(valid))) kept += valid
        }
        skipped += size - kept.size
        return kept
    }

    private fun station(station: Station): Station? =
        (StationInputValidator.validate(station) as? StationInputValidator.Result.Valid)?.station
            ?.copy(addedAt = past(station.addedAt))

    private fun favorites(backup: BackupFavorites): BackupFavorites {
        val stations = backup.stations.keepValid<Station, Station>(StationInputValidator.MAX_IMPORT_ENTRIES, key = { it.uuid }, transform = ::station)
        val uuids = stations.mapTo(HashSet()) { it.uuid }
        val assignments = backup.stationFolders.entries.mapNotNull { (uuid, folder) ->
            FavoriteFolder.normalizeName(folder)?.takeIf { uuid.trim() in uuids }?.let { uuid.trim() to it }
        }
        // The folder list first: it has the order and the empty ones.
        val folders = (backup.folders.mapNotNull { FavoriteFolder.normalizeName(it) } + assignments.map { it.second })
            .distinctBy { FavoriteFolder.nameKey(it) }
            .take(MAX_FOLDERS)
        val folderKeys = folders.mapTo(HashSet()) { FavoriteFolder.nameKey(it) }
        return BackupFavorites(
            folders = folders,
            stations = stations,
            stationFolders = assignments.filter { FavoriteFolder.nameKey(it.second) in folderKeys }.toMap(),
            customStations = backup.customStations
                .keepValid<Station, Station>(StationInputValidator.MAX_IMPORT_ENTRIES, key = { it.uuid }, transform = ::station),
        )
    }

    /** Texts and ids are cleaned again when the songs are stored; here only what cannot be stored goes. */
    private fun savedTracks(tracks: List<SavedTrack>): List<SavedTrack> =
        tracks.keepValid<SavedTrack, SavedTrack>(SavedTracksRepository.MAX_TRACKS, key = { it.id }) { track ->
            SavedTracksRepository.idOf(track.title, track.artist)?.let { track.copy(id = it) }
        }

    private fun podcasts(backup: BackupPodcasts): BackupPodcasts {
        var room = MAX_EPISODES
        val renamed = HashMap<String, String>()
        val podcasts = backup.podcasts.keepValid<BackupPodcast, BackupPodcast>(MAX_PODCASTS, key = { it.feedUrl }) { podcast ->
            val feedUrl = webAddress(podcast.feedUrl)?.let(FeedUrls::normalize) ?: return@keepValid null
            renamed[podcast.feedUrl] = feedUrl
            val episodes = podcast.episodes.keepValid<BackupEpisode, BackupEpisode>(room, key = { it.guid }, transform = ::episode)
            room -= episodes.size
            podcast.copy(
                feedUrl = feedUrl,
                title = clean(podcast.title, MAX_TITLE) ?: feedUrl.take(MAX_TITLE),
                author = clean(podcast.author, MAX_TITLE),
                artworkUrl = webAddress(podcast.artworkUrl),
                websiteUrl = webAddress(podcast.websiteUrl),
                subscribedAtMs = past(podcast.subscribedAtMs),
                episodes = episodes,
            )
        }
        val known = podcasts.flatMapTo(HashSet()) { podcast -> podcast.episodes.map { BackupEpisodeRef(podcast.feedUrl, it.guid) } }
        return BackupPodcasts(
            podcasts = podcasts,
            upNext = backup.upNext.keepValid<BackupEpisodeRef, BackupEpisodeRef>(EpisodeQueue.MAX_EPISODES, key = { it }) { ref ->
                renamed[ref.feedUrl]?.let { ref.copy(feedUrl = it) }?.takeIf { it in known }
            },
        )
    }

    private fun episode(episode: BackupEpisode): BackupEpisode? {
        val guid = episode.guid.takeIf { it.isNotBlank() && it.length <= MAX_GUID && it.none(Char::isISOControl) } ?: return null
        val audioUrl = webAddress(episode.audioUrl) ?: return null
        return BackupEpisode(
            guid = guid,
            title = clean(episode.title, MAX_TITLE) ?: return null,
            audioUrl = audioUrl,
            mimeType = clean(episode.mimeType, 100),
            publishedAtMs = episode.publishedAtMs?.takeIf { it >= 0L },
            durationMs = episode.durationMs?.takeIf { it in 1L..MAX_EPISODE_MS },
            positionMs = if (episode.played) 0L else episode.positionMs.coerceIn(0L, MAX_EPISODE_MS),
            played = episode.played,
            updatedAtMs = past(episode.updatedAtMs),
        )
    }

    private fun podcastSettings(settings: BackupPodcastSettings): BackupPodcastSettings {
        val rules = CleanupRules(
            keepPerPodcast = settings.cleanupKeepPerPodcast,
            maxBytes = settings.cleanupMaxBytes,
        ).sanitized()
        return settings.copy(
            speed = settings.speed.takeIf { it in PodcastPlayer.MIN_SPEED..PodcastPlayer.MAX_SPEED } ?: 1f,
            cleanupKeepPerPodcast = rules.keepPerPodcast,
            cleanupMaxBytes = rules.maxBytes,
        )
    }

    /** A one-time alarm whose moment was before today's restore must not ring tomorrow. */
    private fun alarm(values: JsonObject, createdAtMs: Long): JsonObject {
        val alarm = SettingsBackupSchema.keepAllowed(values, SettingsBackupSchema.alarm)
        val stored = SettingsBackupSchema.read(alarm, SettingsBackupSchema.alarm)
        val days = stored[AppSettings.KEY_ALARM_DAYS] as? Int ?: AlarmSchedule.DAYS_WEEKDAYS
        if (stored[AppSettings.KEY_ALARM_ENABLED] != true || AlarmSchedule.isRepeating(days)) return alarm
        val rang = AlarmSchedule.nextTrigger(
            ZonedDateTime.ofInstant(Instant.ofEpochMilli(createdAtMs), zone()),
            stored[AppSettings.KEY_ALARM_HOUR] as? Int ?: 7,
            stored[AppSettings.KEY_ALARM_MINUTE] as? Int ?: 0,
            days,
        ).toInstant().toEpochMilli()
        if (rang > now()) return alarm
        return JsonObject(alarm + (AppSettings.KEY_ALARM_ENABLED to JsonPrimitive(false)))
    }

    private fun reminders(reminders: List<ProgramReminder>): List<ProgramReminder> =
        reminders.keepValid<ProgramReminder, ProgramReminder>(MAX_REMINDERS, key = { it.id }) { reminder ->
            val station = station(reminder.toStation()) ?: return@keepValid null
            if (reminder.hour !in 0..23 || reminder.minute !in 0..59) return@keepValid null
            val days = reminder.days and AlarmSchedule.DAYS_ALL
            // Planned anew for this device; a one-time reminder only if its moment is still ahead.
            val plannedAt = reminder.plannedAtMs
            val isAhead = AlarmSchedule.isRepeating(days) || (plannedAt != null && plannedAt > now())
            reminder.withStation(station).copy(
                id = reminder.id.takeIf { it.matches(REMINDER_ID) } ?: UUID.randomUUID().toString(),
                title = clean(reminder.title, MAX_TITLE).orEmpty(),
                days = days,
                enabled = reminder.enabled && isAhead,
                plannedDate = null,
                plannedAtMs = null,
                missedAtMs = null,
            )
        }

    private fun history(history: BackupHistory): BackupHistory {
        val oldest = now() - SongHistoryRepository.MAX_AGE_MS
        return BackupHistory(
            stations = history.stations.keepValid<BackupRecentStation, BackupRecentStation>(MAX_HISTORY_STATIONS, key = { it.station.uuid }) { recent ->
                station(recent.station)?.let {
                    BackupRecentStation(it, past(recent.lastPlayedAtMs), recent.playCount.coerceIn(1, 1_000_000))
                }
            },
            songs = history.songs.keepValid<BackupPlayedSong, BackupPlayedSong>(MAX_HISTORY_SONGS) { song ->
                val title = clean(song.title, MAX_TITLE) ?: return@keepValid null
                if (song.playedAtMs !in oldest..now()) return@keepValid null
                BackupPlayedSong(
                    stationUuid = stationId(song.stationUuid) ?: return@keepValid null,
                    stationName = clean(song.stationName, MAX_NAME).orEmpty(),
                    rawTitle = clean(song.rawTitle, MAX_TITLE) ?: title,
                    artist = clean(song.artist, MAX_NAME),
                    title = title,
                    playedAtMs = song.playedAtMs,
                )
            },
        )
    }

    private fun statistics(statistics: BackupStatistics): BackupStatistics {
        val today = Instant.ofEpochMilli(now()).atZone(zone()).toLocalDate().toEpochDay()
        val days = (today - MAX_STATISTICS_DAYS)..today
        return BackupStatistics(
            enabled = statistics.enabled,
            days = statistics.days.keepValid<BackupListeningDay, BackupListeningDay>(MAX_STATISTICS_ROWS, key = { it.day to it.stationUuid }) { row ->
                val uuid = stationId(row.stationUuid)
                if (uuid == null || row.day !in days || row.listenedMs !in 1L..MAX_LISTENED_MS) return@keepValid null
                row.copy(stationUuid = uuid, stationName = clean(row.stationName, MAX_NAME).orEmpty())
            },
            songs = statistics.songs.keepValid<BackupListeningSong, BackupListeningSong>(MAX_STATISTICS_ROWS) { row ->
                val title = clean(row.title, MAX_NAME) ?: return@keepValid null
                if (row.day !in days || row.plays !in 1..MAX_PLAYS) return@keepValid null
                row.copy(artist = clean(row.artist, MAX_NAME).orEmpty(), title = title)
            },
        )
    }

    private fun past(timeMs: Long): Long = timeMs.coerceIn(0L, now())

    private fun webAddress(url: String?): String? = url?.trim()?.takeIf(StationInputValidator::isValidStreamUrl)

    private fun stationId(uuid: String): String? =
        uuid.trim().takeIf { it.isNotEmpty() && it.length <= StationInputValidator.MAX_UUID_LENGTH && it.none(Char::isISOControl) }

    private fun clean(text: String?, maxLength: Int): String? =
        text?.filterNot { it.isISOControl() }?.trim()?.take(maxLength)?.trim()?.ifEmpty { null }

    companion object {
        /** Also the limit for writing, so every backup can be read again. */
        const val MAX_BYTES = 24 * 1024 * 1024
        const val MAX_EPISODES = 15_000
        const val MAX_HISTORY_SONGS = 20_000
        const val MAX_STATISTICS_ROWS = 50_000
        internal const val MAX_PODCASTS = 2_000
        internal const val MAX_FOLDERS = 100
        private const val MAX_REMINDERS = 200
        private const val MAX_HISTORY_STATIONS = 5_000
        private const val MAX_TITLE = 500
        private const val MAX_NAME = 160
        private const val MAX_GUID = 2_048
        private const val MAX_PLAYS = 100_000
        private const val MAX_STATISTICS_DAYS = 36_500L
        private val MAX_EPISODE_MS = TimeUnit.DAYS.toMillis(7)

        /** Old days are merged per month and weekday, so one row can hold several days. */
        private val MAX_LISTENED_MS = TimeUnit.DAYS.toMillis(7)
        private val REMINDER_ID = Regex("[A-Za-z0-9_-]{1,64}")

        internal val JSON = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            encodeDefaults = true
            explicitNulls = false
        }

        /** Null as soon as more than [limit] bytes arrive; never buffers more than that. */
        internal fun readBounded(input: InputStream, limit: Int): ByteArray? {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) return out.toByteArray()
                if (out.size() + read > limit) return null
                out.write(buffer, 0, read)
            }
        }
    }
}
