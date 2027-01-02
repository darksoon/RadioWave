// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.data.locale.WeekStart
import de.darksoon.radiowave.core.database.dao.ListeningStatsDao
import de.darksoon.radiowave.core.database.entity.ListeningDayEntity
import de.darksoon.radiowave.core.database.entity.ListeningSongEntity
import de.darksoon.radiowave.core.model.AppSettings
import de.darksoon.radiowave.core.model.ListeningBatch
import de.darksoon.radiowave.core.model.ListeningPeriod
import de.darksoon.radiowave.core.model.ListeningStats
import de.darksoon.radiowave.core.model.TitleStabilizer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** Where the player module hands over what was listened to. */
interface ListeningStatsSink {
    /** The user turned the statistics on. */
    val enabled: Flow<Boolean>

    /** Goes up when the user deletes all statistics; time counted before that is obsolete. */
    val clearCount: StateFlow<Int>

    /** Adds [batch], unless everything was deleted since the caller saw [clearCount]. */
    suspend fun add(batch: ListeningBatch, clearCount: Int)
}

/**
 * Opt-in listening statistics. Nothing leaves the device: no network access, not part of the
 * favourites backup, and the app has Android backup disabled.
 *
 * Retention: after [DETAIL_DAYS] days songs are deleted and listening times are merged per
 * station, month and weekday. Checked at app start and once per day while listening.
 */
@Singleton
class ListeningStatsRepository internal constructor(
    private val dao: ListeningStatsDao,
    private val settingsRepository: SettingsRepository,
    private val today: () -> LocalDate,
    /** For the app language in the settings. */
    private val firstDayOfWeek: (appLanguage: String) -> DayOfWeek,
) : ListeningStatsSink {
    @Inject
    constructor(
        dao: ListeningStatsDao,
        settingsRepository: SettingsRepository,
        @ApplicationContext context: Context,
    ) : this(
        dao,
        settingsRepository,
        LocalDate::now,
        { language ->
            // Not only the default locale: before Android 13 it stays the phone's language.
            val locale = if (language == AppSettings.LANGUAGE_SYSTEM) Locale.getDefault() else Locale.forLanguageTag(language)
            WeekStart.firstDay(context, locale)
        },
    )

    private val writeLock = Mutex()
    private val _clearCount = MutableStateFlow(0)
    @Volatile private var lastCompactedOn: LocalDate? = null

    override val clearCount: StateFlow<Int> = _clearCount.asStateFlow()

    override val enabled: Flow<Boolean> =
        settingsRepository.data.map { it.listeningStatsEnabled }.distinctUntilChanged()

    val hasData: Flow<Boolean> = dao.observeHasData().distinctUntilChanged()

    suspend fun setEnabled(enabled: Boolean) = settingsRepository.setListeningStatsEnabled(enabled)

    override suspend fun add(batch: ListeningBatch, clearCount: Int) {
        // First, so a failure here never makes the caller repeat a batch already stored.
        if (lastCompactedOn != today()) compactOld()
        writeLock.withLock {
            if (clearCount == _clearCount.value) {
                dao.add(batch.times.map { it.toEntity() }, batch.songs.map { it.toEntity() })
            }
        }
    }

    /** Applies the retention, see [DETAIL_DAYS]. */
    suspend fun compactOld() {
        val date = today()
        writeLock.withLock { dao.compact(beforeDay = date.toEpochDay() - DETAIL_DAYS) }
        lastCompactedOn = date
    }

    /** Deletes everything, including time the player has counted but not handed over yet. */
    suspend fun clear() {
        writeLock.withLock {
            _clearCount.value++
            dao.clearAll()
        }
    }

    /**
     * Statistics of the calendar [period] that contains today. "Today" is looked up again with
     * every change of the stored data, so a screen left open past midnight moves on.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(period: ListeningPeriod): Flow<ListeningStats> =
        combine(
            settingsRepository.data.map { it.appLanguage }.distinctUntilChanged(),
            // Emits whenever one of the two tables changes, also with the same value.
            dao.observeHasData(),
        ) { language, _ -> period.dayRange(today(), firstDayOfWeek(language)) }
            .distinctUntilChanged()
            .flatMapLatest { days -> observeDays(days) }

    private fun observeDays(days: LongRange): Flow<ListeningStats> {
        return combine(
            dao.observeDayTotals(days.first, days.last),
            dao.observeTopStations(days.first, days.last, TOP_COUNT),
            dao.observeTopSongs(days.first, days.last, TOP_COUNT),
            dao.observeTopArtists(days.first, days.last, TOP_COUNT),
        ) { totals, stations, songs, artists ->
            val weekdays = DayOfWeek.entries.associateWithTo(LinkedHashMap()) { 0L }
            totals.forEach { weekdays.merge(LocalDate.ofEpochDay(it.day).dayOfWeek, it.totalMs, Long::plus) }
            ListeningStats(
                totalMs = totals.sumOf { it.totalMs },
                weekdayMs = weekdays,
                stations = stations.map { ListeningStats.StationTime(it.stationUuid, it.stationName, it.totalMs) },
                songs = songs.map { ListeningStats.SongPlays(it.artist, it.title, it.totalPlays) },
                artists = artists.map { ListeningStats.ArtistPlays(it.artist, it.totalPlays) },
            )
        }
    }

    companion object {
        /** A bit more than a year, so the running year always has full detail. */
        const val DETAIL_DAYS = 400L
        const val TOP_COUNT = 5
        private const val MAX_TEXT_LENGTH = 160

        private fun clean(value: String): String =
            TitleStabilizer.cleanForDisplay(value).take(MAX_TEXT_LENGTH).trim()

        private fun ListeningBatch.StationDay.toEntity() =
            ListeningDayEntity(day, stationUuid, clean(stationName), listenedMs)

        private fun ListeningBatch.SongDay.toEntity(): ListeningSongEntity {
            val cleanArtist = clean(artist)
            val cleanTitle = clean(title)
            return ListeningSongEntity(
                day = day,
                artistKey = TitleStabilizer.comparisonKey(cleanArtist),
                titleKey = TitleStabilizer.comparisonKey(cleanTitle),
                artist = cleanArtist,
                title = cleanTitle,
                plays = plays,
            )
        }
    }
}
