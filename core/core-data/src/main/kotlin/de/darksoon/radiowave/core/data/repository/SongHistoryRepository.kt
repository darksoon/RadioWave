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
 * Limits: at most [MAX_ENTRIES_PER_STATION] entries per station (enforced on every write) and
 * nothing older than [MAX_AGE_MS] ([pruneExpired] at app start and at most hourly on writes;
 * reads filter by age as well, so an entry never shows longer than 30 days).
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

    @Volatile private var lastPruneAt: Long? = null

    /** Newest first, at most [MAX_ENTRIES_PER_STATION], nothing older than [MAX_AGE_MS]. */
    fun observeStation(stationUuid: String): Flow<List<SongHistoryEntry>> =
        dao.observeForStation(stationUuid, MAX_ENTRIES_PER_STATION).map { list ->
            val cutoff = clock() - MAX_AGE_MS
            list.filter { it.playedAt >= cutoff }.map { it.toDomain() }
        }

    /**
     * Stores a song the station is playing now. Returns true when an entry was written.
     *
     * Nothing is stored when the setting is off, the title is blank, or the song is the same
     * as the station's newest entry from the last [DUPLICATE_WINDOW_MS] (re-tuning the same
     * station, pause and resume, a title re-sent with tiny differences). The same song later
     * on is a new entry.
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

        val now = clock()
        val latest = dao.latestForStation(uuid)
        if (latest != null &&
            now - latest.playedAt < DUPLICATE_WINDOW_MS &&
            TitleStabilizer.isSameTitle(latest.rawTitle, cleanRaw)
        ) {
            return false
        }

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
        )
        if (lastPruneAt.let { it == null || now - it >= PRUNE_INTERVAL_MS }) pruneExpired()
        return true
    }

    /** Deletes entries older than [MAX_AGE_MS]. Runs at app start and at most hourly on writes. */
    suspend fun pruneExpired() {
        val now = clock()
        dao.deleteOlderThan(now - MAX_AGE_MS)
        lastPruneAt = now
    }

    /** Removes the history of one station (e.g. a station on the content blocklist). */
    suspend fun deleteStation(stationUuid: String) {
        dao.deleteStation(stationUuid)
    }

    suspend fun clear() {
        dao.clearAll()
    }

    companion object {
        const val MAX_ENTRIES_PER_STATION = 200
        val MAX_AGE_MS: Long = TimeUnit.DAYS.toMillis(30)
        val DUPLICATE_WINDOW_MS: Long = TimeUnit.MINUTES.toMillis(15)
        val PRUNE_INTERVAL_MS: Long = TimeUnit.HOURS.toMillis(1)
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
