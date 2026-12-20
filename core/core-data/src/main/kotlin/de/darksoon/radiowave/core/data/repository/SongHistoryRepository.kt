// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import de.darksoon.radiowave.core.database.dao.SongHistoryDao
import de.darksoon.radiowave.core.database.entity.SongHistoryEntity
import de.darksoon.radiowave.core.model.SongHistoryEntry
import de.darksoon.radiowave.core.model.TitleStabilizer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local per-station song history ("Zuletzt gespielt"). Nothing leaves the device: no network
 * access, not part of the favourites backup, and the app has Android backup disabled.
 *
 * Limits are enforced on every write: at most [MAX_ENTRIES_PER_STATION] entries per station
 * and nothing older than [MAX_AGE_MS]; [pruneExpired] also runs at app start.
 */
@Singleton
class SongHistoryRepository internal constructor(
    private val dao: SongHistoryDao,
    private val settingsRepository: SettingsRepository,
    private val clock: () -> Long,
) {
    @Inject
    constructor(dao: SongHistoryDao, settingsRepository: SettingsRepository) :
        this(dao, settingsRepository, System::currentTimeMillis)

    /** Newest first, already limited to [MAX_ENTRIES_PER_STATION]. */
    fun observeStation(stationUuid: String): Flow<List<SongHistoryEntry>> =
        dao.observeForStation(stationUuid, MAX_ENTRIES_PER_STATION).map { list -> list.map { it.toDomain() } }

    /**
     * Stores a song the station is playing now. Returns true when an entry was written.
     *
     * Nothing is stored when the setting is off, the title is blank, or the song is the same
     * as the station's newest entry (re-tuning the same station, a title re-sent with tiny
     * differences).
     */
    suspend fun record(
        stationUuid: String,
        stationName: String,
        rawTitle: String?,
        artist: String?,
        title: String,
    ): Boolean {
        if (!settingsRepository.data.first().songHistoryEnabled) return false
        val uuid = stationUuid.trim().takeIf { it.isNotEmpty() } ?: return false
        val cleanTitle = clean(title, MAX_TITLE_LENGTH).takeIf { it.isNotEmpty() } ?: return false
        val cleanArtist = artist?.let { clean(it, MAX_TEXT_LENGTH) }?.takeIf { it.isNotEmpty() }
        val cleanRaw = rawTitle?.let { clean(it, MAX_TITLE_LENGTH) }?.takeIf { it.isNotEmpty() }
            ?: listOfNotNull(cleanArtist, cleanTitle).joinToString(" - ")

        val latest = dao.latestForStation(uuid)
        if (latest != null && TitleStabilizer.isSameTitle(latest.rawTitle, cleanRaw)) return false

        val now = clock()
        dao.insertAndTrim(
            entry = SongHistoryEntity(
                stationUuid = uuid,
                stationName = clean(stationName, MAX_TEXT_LENGTH),
                rawTitle = cleanRaw,
                artist = cleanArtist,
                title = cleanTitle,
                playedAt = now,
            ),
            keepPerStation = MAX_ENTRIES_PER_STATION,
            cutoff = now - MAX_AGE_MS,
        )
        return true
    }

    /** Deletes entries older than [MAX_AGE_MS]. */
    suspend fun pruneExpired() {
        dao.deleteOlderThan(clock() - MAX_AGE_MS)
    }

    suspend fun clear() {
        dao.clearAll()
    }

    companion object {
        const val MAX_ENTRIES_PER_STATION = 200
        val MAX_AGE_MS: Long = TimeUnit.DAYS.toMillis(30)
        private const val MAX_TITLE_LENGTH = 240
        private const val MAX_TEXT_LENGTH = 160

        private fun clean(value: String, maxLength: Int): String =
            TitleStabilizer.cleanForDisplay(value).take(maxLength).trim()
    }
}

private fun SongHistoryEntity.toDomain() = SongHistoryEntry(
    id = id,
    stationUuid = stationUuid,
    stationName = stationName,
    rawTitle = rawTitle,
    artist = artist,
    title = title,
    playedAt = playedAt,
)
