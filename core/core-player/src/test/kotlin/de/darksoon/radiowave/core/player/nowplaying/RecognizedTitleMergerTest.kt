// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.nowplaying

import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.RecognizedTitlePolicy
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.StreamMetadata
import de.darksoon.radiowave.core.player.SongHistoryRecorder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecognizedTitleMergerTest {

    private val bob = Station(uuid = "s1", name = "Radio Bob", streamUrl = "https://bob.example/live")
    private val rock = Station(uuid = "s2", name = "Rock Antenne", streamUrl = "https://rock.example/live")

    private class Harness(scope: TestScope, station: Station) {
        val states = MutableStateFlow(PlayerState(currentStation = station, isPlaying = true))
        val source = ExternalTrackSource()
        private val clock = { scope.testScheduler.currentTime }

        init {
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
                RecognizedTitleMerger(nowMs = clock).run(states, source.track) { decision ->
                    states.update { it.copy(metadata = RecognizedTitlePolicy.applyTo(it.metadata, decision)) }
                }
            }
        }

        fun recognize(title: String, artist: String, atMs: Long) = source.publish(title, artist, atMs)

        /** Like the player's ICY path: copies the previous metadata with the new song. */
        fun streamTitle(artist: String, title: String) = states.update {
            val previous = it.metadata ?: StreamMetadata()
            it.copy(metadata = previous.copy(title = title, artist = artist, rawTitle = "$artist - $title", albumArtUrl = null))
        }

        fun clearStreamTitle() = states.update {
            it.copy(metadata = it.metadata?.copy(title = null, artist = null, rawTitle = null))
        }

        val meta get() = states.value.metadata
    }

    @Test
    fun `recognised song shows when the station sends no title and reaches the history`() = runTest {
        val h = Harness(this, bob)
        runCurrent()
        advanceTimeBy(5_000)
        h.recognize("Bohemian Rhapsody", "Queen", testScheduler.currentTime)
        runCurrent()
        assertEquals("Bohemian Rhapsody", h.meta?.title)
        assertEquals("Queen", h.meta?.artist)
        assertTrue(h.meta!!.isRecognized)
        val change = SongHistoryRecorder.songOf(h.states.value)
        assertEquals("Bohemian Rhapsody", change?.title)
        assertEquals("Queen", change?.artist)
    }

    @Test
    fun `station title has priority and must be quiet for a minute`() = runTest {
        val h = Harness(this, bob)
        h.streamTitle("AC/DC", "Thunderstruck")
        runCurrent()
        advanceTimeBy(20_000)
        h.recognize("Bohemian Rhapsody", "Queen", testScheduler.currentTime)
        runCurrent()
        assertEquals("Thunderstruck", h.meta?.title)

        advanceTimeBy(10_000) // t = 30 s: the station stops sending a title
        h.clearStreamTitle()
        runCurrent()
        advanceTimeBy(59_000)
        runCurrent()
        assertNull(h.meta?.title)
        advanceTimeBy(2_000) // 61 s after the station title went away
        runCurrent()
        assertEquals("Bohemian Rhapsody", h.meta?.title)
        assertTrue(h.meta!!.isRecognized)
    }

    @Test
    fun `station title replaces a recognised one and drops the mark`() = runTest {
        val h = Harness(this, bob)
        runCurrent()
        h.recognize("Bohemian Rhapsody", "Queen", testScheduler.currentTime)
        runCurrent()
        assertTrue(h.meta!!.isRecognized)

        h.streamTitle("AC/DC", "Thunderstruck")
        runCurrent()
        assertEquals("Thunderstruck", h.meta?.title)
        assertFalse(h.meta!!.isRecognized)

        // A newer recognition does not override the station's title.
        advanceTimeBy(30_000)
        h.recognize("Under Pressure", "Queen & David Bowie", testScheduler.currentTime)
        runCurrent()
        assertEquals("Thunderstruck", h.meta?.title)
    }

    @Test
    fun `song recognised before switching station is not used`() = runTest {
        val h = Harness(this, bob)
        runCurrent()
        advanceTimeBy(1_000)
        h.states.update { it.copy(isPlaying = false) }
        runCurrent()
        h.recognize("Bohemian Rhapsody", "Queen", testScheduler.currentTime)
        advanceTimeBy(1_000)
        h.states.update { PlayerState(currentStation = rock, isPlaying = true) }
        runCurrent()
        advanceTimeBy(120_000)
        runCurrent()
        assertNull(h.meta?.title)
    }

    @Test
    fun `recognised song expires`() = runTest {
        val h = Harness(this, bob)
        runCurrent()
        h.recognize("Bohemian Rhapsody", "Queen", testScheduler.currentTime)
        runCurrent()
        assertEquals("Bohemian Rhapsody", h.meta?.title)
        advanceTimeBy(RecognizedTitlePolicy.MAX_AGE_MS + 10)
        runCurrent()
        assertNull(h.meta?.title)
        assertFalse(h.meta!!.isRecognized)
    }

    @Test
    fun `turning the opt-in off clears the recognised song`() = runTest {
        val h = Harness(this, bob)
        runCurrent()
        h.recognize("Bohemian Rhapsody", "Queen", testScheduler.currentTime)
        runCurrent()
        h.source.clear()
        runCurrent()
        assertNull(h.meta?.title)
    }
}
