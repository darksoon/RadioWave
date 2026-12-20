// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.database.dao.SongHistoryDao
import de.darksoon.radiowave.core.database.entity.SongHistoryEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SongHistoryRepositoryTest {

    private val dao = FakeSongHistoryDao()
    private val settings = HistorySettings()
    private var now = 1_700_000_000_000L
    private val repository = SongHistoryRepository(dao, settings, clock = { now })

    @Test
    fun `records a song with raw and parsed fields`() = runTest {
        val written = repository.record("s1", "Radio Bob", "Queen - Bohemian Rhapsody", "Queen", "Bohemian Rhapsody")

        assertTrue(written)
        val entry = repository.observeStation("s1").first().single()
        assertEquals("s1", entry.stationUuid)
        assertEquals("Radio Bob", entry.stationName)
        assertEquals("Queen - Bohemian Rhapsody", entry.rawTitle)
        assertEquals("Queen", entry.artist)
        assertEquals("Bohemian Rhapsody", entry.title)
        assertEquals(now, entry.playedAt)
    }

    @Test
    fun `setting off stores nothing`() = runTest {
        settings.data.value = settings.data.value.copy(songHistoryEnabled = false)

        val written = repository.record("s1", "Radio Bob", "Queen - Bohemian Rhapsody", "Queen", "Bohemian Rhapsody")

        assertFalse(written)
        assertEquals(0, dao.countAll())
    }

    @Test
    fun `turning the setting back on records again`() = runTest {
        settings.data.value = settings.data.value.copy(songHistoryEnabled = false)
        repository.record("s1", "Radio Bob", null, "Queen", "Bohemian Rhapsody")
        settings.data.value = settings.data.value.copy(songHistoryEnabled = true)
        repository.record("s1", "Radio Bob", null, "Queen", "Bohemian Rhapsody")

        assertEquals(1, dao.countAll())
    }

    @Test
    fun `blank title or station is ignored`() = runTest {
        assertFalse(repository.record("s1", "Radio Bob", "", null, "   "))
        assertFalse(repository.record("  ", "Radio Bob", "A - B", "A", "B"))
        assertEquals(0, dao.countAll())
    }

    @Test
    fun `same song as the newest entry is not stored twice`() = runTest {
        repository.record("s1", "Radio Bob", "Queen - Bohemian Rhapsody", "Queen", "Bohemian Rhapsody")
        now += 60_000
        // re-tuned, title re-sent with different case and whitespace
        val written = repository.record("s1", "Radio Bob", "QUEEN  -  Bohemian Rhapsody", "QUEEN", "Bohemian Rhapsody")

        assertFalse(written)
        assertEquals(1, dao.countForStation("s1"))
    }

    @Test
    fun `same song again after the duplicate window is a new entry`() = runTest {
        repository.record("s1", "Radio Bob", "Queen - Bohemian Rhapsody", "Queen", "Bohemian Rhapsody")
        now += TimeUnit.MINUTES.toMillis(14)
        assertFalse(repository.record("s1", "Radio Bob", "Queen - Bohemian Rhapsody", "Queen", "Bohemian Rhapsody"))
        now += TimeUnit.MINUTES.toMillis(2)
        assertTrue(repository.record("s1", "Radio Bob", "Queen - Bohemian Rhapsody", "Queen", "Bohemian Rhapsody"))

        assertEquals(2, dao.countForStation("s1"))
    }

    @Test
    fun `same artist with another short title is stored`() = runTest {
        repository.record("s1", "Radio Bob", "Michael Jackson - Bad", "Michael Jackson", "Bad")
        assertTrue(repository.record("s1", "Radio Bob", "Michael Jackson - Ben", "Michael Jackson", "Ben"))
    }

    @Test
    fun `age clean-up runs at most hourly on writes`() = runTest {
        repository.record("s1", "Radio Bob", "A - First", "A", "First")
        // an expired row that appears after the first clean-up
        dao.insert(
            SongHistoryEntity(
                stationUuid = "s2",
                stationName = "Other",
                rawTitle = "Old - Song",
                artist = "Old",
                title = "Song",
                playedAt = now - TimeUnit.DAYS.toMillis(31),
            ),
        )
        now += TimeUnit.MINUTES.toMillis(30)
        repository.record("s1", "Radio Bob", "B - Second", "B", "Second")
        assertEquals(1, dao.countForStation("s2"))
        // reads never show it
        assertTrue(repository.observeStation("s2").first().isEmpty())

        now += TimeUnit.MINUTES.toMillis(31)
        repository.record("s1", "Radio Bob", "C - Third", "C", "Third")
        assertEquals(0, dao.countForStation("s2"))
    }

    @Test
    fun `deleteStation removes only that station`() = runTest {
        repository.record("s1", "Radio Bob", "A - B", "A", "B")
        repository.record("s2", "Other", "C - D", "C", "D")

        repository.deleteStation("s1")

        assertEquals(0, dao.countForStation("s1"))
        assertEquals(1, dao.countForStation("s2"))
    }

    @Test
    fun `same song on another station or after another song is stored`() = runTest {
        repository.record("s1", "Radio Bob", "Queen - Bohemian Rhapsody", "Queen", "Bohemian Rhapsody")
        repository.record("s2", "Rock Antenne", "Queen - Bohemian Rhapsody", "Queen", "Bohemian Rhapsody")
        now += 1_000
        repository.record("s1", "Radio Bob", "ABBA - Waterloo", "ABBA", "Waterloo")
        now += 1_000
        repository.record("s1", "Radio Bob", "Queen - Bohemian Rhapsody", "Queen", "Bohemian Rhapsody")

        assertEquals(3, dao.countForStation("s1"))
        assertEquals(1, dao.countForStation("s2"))
        assertEquals(
            listOf("Bohemian Rhapsody", "Waterloo", "Bohemian Rhapsody"),
            repository.observeStation("s1").first().map { it.title },
        )
    }

    @Test
    fun `missing raw title is built from artist and title`() = runTest {
        repository.record("s1", "Radio Bob", null, "Queen", "Bohemian Rhapsody")
        repository.record("s2", "Radio Bob", "  ", null, "Waterloo")

        assertEquals("Queen - Bohemian Rhapsody", repository.observeStation("s1").first().single().rawTitle)
        val noArtist = repository.observeStation("s2").first().single()
        assertEquals("Waterloo", noArtist.rawTitle)
        assertNull(noArtist.artist)
    }

    @Test
    fun `control characters are removed and long text is capped`() = runTest {
        val longTitle = "x".repeat(1_000)
        repository.record("s1", "Radio\u0000 Bob", "Queen\n- Song\u0007", "Queen\t", longTitle)

        val entry = repository.observeStation("s1").first().single()
        assertEquals("Radio Bob", entry.stationName)
        assertEquals("Queen - Song", entry.rawTitle)
        assertEquals("Queen", entry.artist)
        assertEquals(240, entry.title.length)
    }

    @Test
    fun `at most 200 entries per station are kept, newest first`() = runTest {
        repeat(SongHistoryRepository.MAX_ENTRIES_PER_STATION + 25) { index ->
            now += 1_000
            repository.record("s1", "Radio Bob", "Artist - Song $index", "Artist", "Song $index")
        }
        repository.record("s2", "Other", "Other - Song", "Other", "Song")

        assertEquals(SongHistoryRepository.MAX_ENTRIES_PER_STATION, dao.countForStation("s1"))
        assertEquals(1, dao.countForStation("s2"))
        val titles = repository.observeStation("s1").first().map { it.title }
        assertEquals("Song 224", titles.first())
        assertEquals("Song 25", titles.last())
    }

    @Test
    fun `entries older than 30 days are removed on the next write`() = runTest {
        repository.record("s1", "Radio Bob", "Old - Song", "Old", "Song")
        repository.record("s2", "Other", "Old - Other", "Old", "Other")
        now += TimeUnit.DAYS.toMillis(30) + 1
        repository.record("s1", "Radio Bob", "New - Song", "New", "Song")

        assertEquals(listOf("New"), repository.observeStation("s1").first().map { it.artist })
        assertEquals(0, dao.countForStation("s2"))
    }

    @Test
    fun `entry exactly 30 days old is kept`() = runTest {
        repository.record("s1", "Radio Bob", "Old - Song", "Old", "Song")
        now += TimeUnit.DAYS.toMillis(30)
        repository.pruneExpired()

        assertEquals(1, dao.countAll())
    }

    @Test
    fun `pruneExpired removes old entries without a write`() = runTest {
        repository.record("s1", "Radio Bob", "Old - Song", "Old", "Song")
        now += TimeUnit.DAYS.toMillis(31)
        repository.pruneExpired()

        assertEquals(0, dao.countAll())
    }

    @Test
    fun `clear removes every station`() = runTest {
        repository.record("s1", "Radio Bob", "A - B", "A", "B")
        repository.record("s2", "Other", "C - D", "C", "D")

        repository.clear()

        assertEquals(0, dao.countAll())
        assertTrue(repository.observeStation("s1").first().isEmpty())
    }
}

/** In-memory stand-in with the same semantics as the Room queries (tested in core-database). */
private class FakeSongHistoryDao : SongHistoryDao() {
    private val rows = MutableStateFlow<List<SongHistoryEntity>>(emptyList())
    private var nextId = 1L

    private fun sorted(list: List<SongHistoryEntity>) =
        list.sortedWith(compareByDescending<SongHistoryEntity> { it.playedAt }.thenByDescending { it.id })

    override fun observeForStation(stationUuid: String, limit: Int): Flow<List<SongHistoryEntity>> =
        rows.map { list -> sorted(list.filter { it.stationUuid == stationUuid }).take(limit) }

    override suspend fun latestForStation(stationUuid: String): SongHistoryEntity? =
        sorted(rows.value.filter { it.stationUuid == stationUuid }).firstOrNull()

    override suspend fun countForStation(stationUuid: String): Int = rows.value.count { it.stationUuid == stationUuid }

    override suspend fun countAll(): Int = rows.value.size

    override suspend fun insert(entry: SongHistoryEntity): Long {
        val id = nextId++
        rows.value = rows.value + entry.copy(id = id)
        return id
    }

    override suspend fun trimStation(stationUuid: String, keep: Int) {
        val keepIds = sorted(rows.value.filter { it.stationUuid == stationUuid }).take(keep).map { it.id }.toSet()
        rows.value = rows.value.filter { it.stationUuid != stationUuid || it.id in keepIds }
    }

    override suspend fun deleteOlderThan(cutoff: Long) {
        rows.value = rows.value.filter { it.playedAt >= cutoff }
    }

    override suspend fun clearAll() {
        rows.value = emptyList()
    }

    override suspend fun deleteStation(stationUuid: String) {
        rows.value = rows.value.filterNot { it.stationUuid == stationUuid }
    }
}

private class HistorySettings : SettingsRepository(ApplicationProvider.getApplicationContext()) {
    override val data = MutableStateFlow(AppSettingsState())
    override fun initialSnapshotBlocking() = data.value
}
