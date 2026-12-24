// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import androidx.test.core.app.ApplicationProvider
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

    // Like the playback service: only the application context, no activity.
    // One test for all steps: the DataStore file is a process-wide singleton.
    @Test
    fun `save, look up by id, cap and remove`() = runBlocking {
        val repository = SavedTracksRepository(ApplicationProvider.getApplicationContext())
        repository.clear()

        repository.save(" Waterloo ", "ABBA", "Radio Bob")
        repository.save("waterloo", "Abba", "Rock Antenne")
        val saved = repository.tracks.first().single()
        assertEquals(SavedTracksRepository.idOf("Waterloo", "ABBA"), saved.id)
        assertEquals("Rock Antenne", saved.stationName)

        repository.remove(saved.id)
        repository.remove(saved.id)
        assertTrue(repository.tracks.first().isEmpty())

        repeat(SavedTracksRepository.MAX_TRACKS + 1) { repository.save("Song $it", null, "Radio Bob") }
        val full = repository.tracks.first()
        assertEquals(SavedTracksRepository.MAX_TRACKS, full.size)
        assertEquals("Song 100", full.first().title)
        assertEquals("Song 1", full.last().title)
        repository.clear()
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
