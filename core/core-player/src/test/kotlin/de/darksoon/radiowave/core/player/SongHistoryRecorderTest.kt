// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.StreamMetadata
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SongHistoryRecorderTest {

    private val bob = Station(uuid = "s1", name = "Radio Bob", streamUrl = "https://bob.example/live")
    private val rock = Station(uuid = "s2", name = "Rock Antenne", streamUrl = "https://rock.example/live")

    private fun state(
        station: Station?,
        title: String?,
        artist: String? = null,
        raw: String? = null,
        art: String? = null,
        playing: Boolean = true,
    ) =
        PlayerState(
            currentStation = station,
            isPlaying = playing,
            metadata = if (title == null && artist == null) null else StreamMetadata(title, artist, art, raw),
        )

    @Test
    fun `song with artist becomes one change with raw text`() {
        val song = SongHistoryRecorder.songOf(state(bob, "Bohemian Rhapsody", "Queen", raw = "Queen - Bohemian Rhapsody"))
        assertEquals(
            SongHistoryRecorder.SongChange("s1", "Radio Bob", "Queen - Bohemian Rhapsody", "Queen", "Bohemian Rhapsody"),
            song,
        )
    }

    @Test
    fun `no station, no metadata or station name only is not a song`() {
        assertNull(SongHistoryRecorder.songOf(state(null, "Song", "Artist")))
        assertNull(SongHistoryRecorder.songOf(state(bob, null)))
        assertNull(SongHistoryRecorder.songOf(state(bob, "RADIO BOB")))
    }

    @Test
    fun `slogans naming the station are skipped`() {
        assertNull(SongHistoryRecorder.songOf(state(bob, "die beste Rockmusik", "Radio Bob")))
        assertNull(SongHistoryRecorder.songOf(state(bob, "Nur bei Radio Bob!")))
    }

    @Test
    fun `song title containing a station name with a real artist is kept`() {
        val radio = Station(uuid = "s3", name = "Radio", streamUrl = "https://radio.example/live")
        val song = SongHistoryRecorder.songOf(state(radio, "Radio Ga Ga", "Queen"))
        assertEquals("Radio Ga Ga", song?.title)
        assertEquals("Queen", song?.artist)
    }

    @Test
    fun `nothing is recorded while paused or buffering`() {
        assertNull(SongHistoryRecorder.songOf(state(bob, "Bohemian Rhapsody", "Queen", playing = false)))
    }

    @Test
    fun `station name must be a whole word of at least five characters`() {
        val radio = Station(uuid = "s3", name = "Radio", streamUrl = "https://radio.example/live")
        assertEquals("Radioactive", SongHistoryRecorder.songOf(state(radio, "Radioactive"))?.title)
        assertNull(SongHistoryRecorder.songOf(state(radio, "Radio - immer gute Musik", "Radio")))
        val short = Station(uuid = "s4", name = "Rock", streamUrl = "https://rock4.example/live")
        assertEquals("Rock Me", SongHistoryRecorder.songOf(state(short, "Rock Me"))?.title)
    }

    @Test
    fun `title without artist is a song`() {
        val song = SongHistoryRecorder.songOf(state(bob, "Waterloo"))
        assertEquals("Waterloo", song?.title)
        assertNull(song?.artist)
    }

    @Test
    fun `changes are collapsed - cover updates and repeats are not new songs`() = runBlocking {
        val states = flowOf(
            PlayerState(currentStation = bob),
            state(bob, "Bohemian Rhapsody", "Queen", playing = false),
            state(bob, "Bohemian Rhapsody", "Queen"),
            state(bob, "Bohemian Rhapsody", "Queen", art = "https://cover.example/1.jpg"),
            state(bob, "Waterloo", "ABBA"),
            state(bob, "Waterloo", "ABBA"),
            state(rock, "Waterloo", "ABBA"),
            PlayerState(),
            state(rock, "Waterloo", "ABBA"),
        )

        val changes = SongHistoryRecorder.songChanges(states).toList()

        assertEquals(
            listOf("s1:Bohemian Rhapsody", "s1:Waterloo", "s2:Waterloo", "s2:Waterloo"),
            changes.map { "${it.stationUuid}:${it.title}" },
        )
    }

    @Test
    fun `a song replayed by rewinding is not recorded again`() = runBlocking {
        val first = state(bob, "Song A", "Artist A")
        val second = state(bob, "Song B", "Artist B")
        val changes = SongHistoryRecorder.songChanges(
            flowOf(first, second, first.copy(isReplay = true), second.copy(isReplay = true)),
        ).toList()

        assertEquals(listOf("Song A", "Song B"), changes.map { it.title })
    }
}
