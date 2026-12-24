// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.model.SavedTrack
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SavedTracksRepositoryTest {

    private fun track(title: String, savedAt: Long, artist: String? = null) =
        SavedTrack(SavedTracksRepository.idOf(title, artist)!!, title, artist, "Radio Bob", savedAt)

    // Like the playback service: only the application context, no activity.
    // One test for all steps: the DataStore file is a process-wide singleton.
    @Test
    fun `save, remove, merge and a full list`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repository = SavedTracksRepository(context)
        repository.clear()

        assertEquals(SaveSongResult.SAVED, repository.save(" Waterloo ", "ABBA", "Radio Bob"))
        assertEquals(SaveSongResult.SAVED, repository.save("waterloo", "Abba", "Rock Antenne"))
        assertEquals(SaveSongResult.NO_TITLE, repository.save("  ", "ABBA", "Radio Bob"))
        val saved = repository.tracks.first().single()
        assertEquals(SavedTracksRepository.idOf("Waterloo", "ABBA"), saved.id)
        assertEquals("Rock Antenne", saved.stationName)

        // Fill up to one free place, then use it.
        val max = SavedTracksRepository.MAX_TRACKS
        assertEquals(
            SavedTracksBackup.MergeResult(added = max - 2, notAdded = 0),
            repository.merge(List(max - 2) { track("Song $it", savedAt = 1_000L + it) }),
        )
        assertEquals(SaveSongResult.SAVED, repository.save("Last one", null, "Radio Bob"))

        // Full: a new song is refused, nothing is lost, a saved one can still be renewed.
        val full = repository.tracks.first()
        assertEquals(max, full.size)
        assertEquals(SaveSongResult.LIST_FULL, repository.save("Too many", null, "Radio Bob"))
        assertEquals(full, repository.tracks.first())
        assertEquals(SaveSongResult.SAVED, repository.save("Song 0", null, "Radio Bob"))
        assertEquals(max, repository.tracks.first().size)
        assertEquals("Song 0", repository.tracks.first().first().title)
        assertEquals(
            SavedTracksBackup.MergeResult(added = 0, notAdded = 1),
            repository.merge(listOf(track("Too many", 1L), track("Last one", 1L))),
        )

        repository.remove(saved.id)
        repository.remove(saved.id)
        assertEquals(max - 1, repository.tracks.first().size)
        assertEquals(SaveSongResult.SAVED, repository.save("Too many", null, "Radio Bob"))
        repository.clear()
        assertTrue(repository.allTracks().isEmpty())

        // An unreadable list: reported, refuses changes, can be deleted, then works again.
        context.savedTracksStore.edit { it[stringPreferencesKey("bookmarks_v1")] = "[{broken" }
        assertTrue(repository.results.first().isFailure)
        assertTrue(runCatching { repository.save("Waterloo", "ABBA", "Radio Bob") }.isFailure)
        repository.clear()
        assertEquals(emptyList<SavedTrack>(), repository.results.first().getOrNull())
        assertEquals(SaveSongResult.SAVED, repository.save("Waterloo", "ABBA", "Radio Bob"))
        repository.clear()
    }

    @Test
    fun `merge keeps existing songs and sorts new ones in by date`() {
        val existing = listOf(track("B", 20L, "x"), track("A", 10L))
        val merged = SavedTracksRepository.mergeTracks(
            existing,
            listOf(track("a", 99L), track("C", 15L), track("C", 12L), track("D", 5L)),
            now = 100L,
        )
        assertEquals(listOf("B" to 20L, "C" to 15L, "A" to 10L, "D" to 5L), merged.tracks.map { it.title to it.savedAt })
        assertEquals(SavedTracksBackup.MergeResult(added = 2, notAdded = 0), merged.result)
    }

    @Test
    fun `merge cleans a foreign backup`() {
        val merged = SavedTracksRepository.mergeTracks(
            emptyList(),
            listOf(
                SavedTrack("wrong id", " Jóga\u0000 ", " ", "Radio Bob", savedAt = 9_999L),
                SavedTrack("x", "\n", "Nobody", "", savedAt = -5L),
            ),
            now = 100L,
        )
        assertEquals(listOf(SavedTrack(SavedTracksRepository.idOf("Jóga", null)!!, "Jóga", null, "Radio Bob", 100L)), merged.tracks)
    }

    @Test
    fun `id ignores case and outer spaces but not the artist`() {
        val id = SavedTracksRepository.idOf("Jóga", "Björk")
        assertEquals(id, SavedTracksRepository.idOf(" JÓGA ", "BJÖRK "))
        assertNotEquals(id, SavedTracksRepository.idOf("Jóga", null))
        assertEquals(SavedTracksRepository.idOf("Jóga", null), SavedTracksRepository.idOf("Jóga", "  "))
        assertNull(SavedTracksRepository.idOf("  ", "Björk"))
    }
}
