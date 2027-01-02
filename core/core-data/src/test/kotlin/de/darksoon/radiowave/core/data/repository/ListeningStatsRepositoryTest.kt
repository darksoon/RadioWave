// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.database.dao.DayTotalRow
import de.darksoon.radiowave.core.database.dao.ListeningStatsDao
import de.darksoon.radiowave.core.database.dao.TopArtistRow
import de.darksoon.radiowave.core.database.dao.TopSongRow
import de.darksoon.radiowave.core.database.dao.TopStationRow
import de.darksoon.radiowave.core.database.entity.ListeningDayEntity
import de.darksoon.radiowave.core.database.entity.ListeningSongEntity
import de.darksoon.radiowave.core.model.ListeningBatch
import de.darksoon.radiowave.core.model.ListeningPeriod
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ListeningStatsRepositoryTest {

    private val dao = FakeListeningStatsDao()
    private val settings = StatsSettings()
    private var today = LocalDate.of(2026, 12, 24) // Thursday
    private val repository = ListeningStatsRepository(
        dao,
        settings,
        { today },
        { language -> if (language == "en") DayOfWeek.SUNDAY else DayOfWeek.MONDAY },
    )

    private fun batch(day: LocalDate, ms: Long, vararg songs: ListeningBatch.SongDay) =
        ListeningBatch(listOf(ListeningBatch.StationDay(day.toEpochDay(), "s1", "Radio Bob", ms)), songs.toList())

    @Test
    fun `statistics are off by default`() = runTest {
        assertFalse(AppSettingsState().listeningStatsEnabled)
        assertFalse(repository.enabled.first())
    }

    @Test
    fun `the week starts as in the app language`() = runTest {
        // Sunday before today's Thursday
        repository.add(batch(today.minusDays(4), 9_000), repository.clearCount.value)
        settings.data.value = AppSettingsState(appLanguage = "de")
        assertEquals(0L, repository.observe(ListeningPeriod.WEEK).first().totalMs)
        settings.data.value = AppSettingsState(appLanguage = "en")
        assertEquals(9_000L, repository.observe(ListeningPeriod.WEEK).first().totalMs)
    }

    @Test
    fun `weekdays and total of the week, other weeks left out`() = runTest {
        repository.add(batch(today, 1_000), repository.clearCount.value)
        repository.add(batch(today.minusDays(3), 500), repository.clearCount.value)
        repository.add(batch(today.minusDays(4), 9_000), repository.clearCount.value)

        val week = repository.observe(ListeningPeriod.WEEK).first()
        assertEquals(1_500L, week.totalMs)
        assertEquals(7, week.weekdayMs.size)
        assertEquals(1_000L, week.weekdayMs[DayOfWeek.THURSDAY])
        assertEquals(500L, week.weekdayMs[DayOfWeek.MONDAY])
        assertEquals(0L, week.weekdayMs[DayOfWeek.SUNDAY])
        assertEquals(10_500L, repository.observe(ListeningPeriod.ALL).first().totalMs)
    }

    @Test
    fun `an open screen moves on to the new week`() = runTest(UnconfinedTestDispatcher()) {
        val totals = mutableListOf<Long>()
        backgroundScope.launch { repository.observe(ListeningPeriod.WEEK).collect { totals += it.totalMs } }
        repository.add(batch(today, 1_000), repository.clearCount.value)
        runCurrent()
        assertEquals(1_000L, totals.last())

        today = today.plusDays(4) // Monday
        repository.add(batch(today, 300), repository.clearCount.value)
        runCurrent()
        assertEquals(300L, totals.last())
    }

    @Test
    fun `spelling variants of a song get the same key`() = runTest {
        val day = today.toEpochDay()
        repository.add(
            batch(
                today,
                1,
                ListeningBatch.SongDay(day, "AC/DC", "Thunder  struck", 1),
                ListeningBatch.SongDay(day, "ac/dc ", "THUNDER STRUCK", 1),
            ),
            repository.clearCount.value,
        )
        assertEquals(1, dao.songs.map { it.artistKey to it.titleKey }.toSet().size)
        assertEquals("Thunder struck", dao.songs.first().title)
    }

    @Test
    fun `clear deletes and rejects time counted before it`() = runTest {
        val before = repository.clearCount.value
        repository.add(batch(today, 1_000), before)
        repository.clear()
        repository.add(batch(today, 2_000), before)
        assertTrue(dao.days.value.isEmpty())

        repository.add(batch(today, 3_000), repository.clearCount.value)
        assertEquals(3_000L, repository.observe(ListeningPeriod.WEEK).first().totalMs)
    }

    @Test
    fun `retention runs once per day`() = runTest {
        repository.add(batch(today, 1), 0)
        repository.add(batch(today, 1), 0)
        assertEquals(listOf(today.toEpochDay() - 400), dao.compactedBefore)
        today = today.plusDays(1)
        repository.add(batch(today, 1), 0)
        assertEquals(2, dao.compactedBefore.size)
    }
}

private class StatsSettings : SettingsRepository(ApplicationProvider.getApplicationContext()) {
    override val data = MutableStateFlow(AppSettingsState())
    override fun initialSnapshotBlocking() = data.value
}

/** Totals only; the SQL itself is covered by DatabaseMigration6To7Test. */
private class FakeListeningStatsDao : ListeningStatsDao() {
    val days = MutableStateFlow<List<ListeningDayEntity>>(emptyList())
    val songs = mutableListOf<ListeningSongEntity>()
    val compactedBefore = mutableListOf<Long>()

    override suspend fun add(days: List<ListeningDayEntity>, songs: List<ListeningSongEntity>) {
        this.days.value += days
        this.songs += songs
    }

    override suspend fun compact(beforeDay: Long) {
        compactedBefore += beforeDay
    }

    override suspend fun clearAll() {
        days.value = emptyList()
        songs.clear()
    }

    override fun observeDayTotals(fromDay: Long, toDay: Long): Flow<List<DayTotalRow>> = days.map { rows ->
        rows.filter { it.day in fromDay..toDay }
            .groupBy { it.day }
            .map { (day, list) -> DayTotalRow(day, list.sumOf { it.listenedMs }) }
    }

    override fun observeTopStations(fromDay: Long, toDay: Long, limit: Int) = flowOf(emptyList<TopStationRow>())
    override fun observeTopSongs(fromDay: Long, toDay: Long, limit: Int) = flowOf(emptyList<TopSongRow>())
    override fun observeTopArtists(fromDay: Long, toDay: Long, limit: Int) = flowOf(emptyList<TopArtistRow>())
    override fun observeHasData(): Flow<Boolean> = days.map { it.isNotEmpty() }
    override suspend fun deleteStation(stationUuid: String) = Unit
    override suspend fun insertDay(row: ListeningDayEntity) = Unit
    override suspend fun addToDay(day: Long, stationUuid: String, stationName: String, listenedMs: Long) = Unit
    override suspend fun insertSong(row: ListeningSongEntity) = Unit
    override suspend fun addToSong(day: Long, artistKey: String, titleKey: String, plays: Int) = Unit
    override suspend fun getDaysBefore(beforeDay: Long) = emptyList<ListeningDayEntity>()
    override suspend fun deleteDay(day: Long, stationUuid: String) = Unit
    override suspend fun deleteSongsBefore(beforeDay: Long) = Unit
    override suspend fun clearDays() = Unit
    override suspend fun clearSongs() = Unit
}
