// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.nowplaying

import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.RecognizedTitlePolicy
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.StreamMetadata
import de.darksoon.radiowave.core.player.SongHistoryRecorder
import de.darksoon.radiowave.core.model.StreamTitleParser
import de.darksoon.radiowave.core.model.TitleStabilizer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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

    /**
     * The merger wired to a player-state stand-in whose station-title path mirrors
     * PlayerControllerImpl (onStreamTitleCandidate → real [TitleStabilizer] → clearStreamTitle /
     * applyStreamTitle with the [RecognizedTitlePolicy] guards).
     */
    private class Harness(private val scope: TestScope, station: Station) {
        val states = MutableStateFlow(PlayerState(currentStation = station, isPlaying = true))
        val source = ExternalTrackSource()
        val history = mutableListOf<StreamMetadata?>()
        private val clock = { scope.testScheduler.currentTime }
        private var pending: TitleStabilizer.Pending? = null
        private var holdJob: Job? = null

        init {
            val dispatcher = UnconfinedTestDispatcher(scope.testScheduler)
            scope.backgroundScope.launch(dispatcher) {
                RecognizedTitleMerger(nowMs = clock).run(states, source.track) { decision ->
                    states.update { it.copy(metadata = RecognizedTitlePolicy.applyTo(it.metadata, decision)) }
                }
            }
            scope.backgroundScope.launch(dispatcher) { states.collect { history += it.metadata } }
        }

        fun recognize(title: String, artist: String, atMs: Long) = source.publish(title, artist, atMs)

        /** A StreamTitle from the station, through the real TitleStabilizer. */
        fun icy(raw: String) {
            val station = states.value.currentStation
            handle(
                TitleStabilizer.offer(
                    shown = shownStreamTitle(states.value.metadata),
                    pending = pending,
                    candidate = raw,
                    nowMs = clock(),
                    stationKey = station?.uuid,
                    stationName = station?.name,
                ),
            )
        }

        private fun handle(result: TitleStabilizer.Result) {
            pending = result.pending
            when (val action = result.action) {
                TitleStabilizer.Action.Keep -> if (result.pending == null) holdJob?.cancel()
                is TitleStabilizer.Action.Show -> {
                    holdJob?.cancel()
                    val text = action.text
                    if (text == null) clearStreamTitle() else applyStreamTitle(text)
                }
                is TitleStabilizer.Action.HoldUntil -> {
                    holdJob?.cancel()
                    holdJob = scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
                        delay((action.atMs - clock()).coerceAtLeast(0L))
                        val station = states.value.currentStation
                        handle(TitleStabilizer.onHoldExpired(pending, clock(), station?.uuid, station?.name))
                    }
                }
            }
        }

        private fun shownStreamTitle(meta: StreamMetadata?): String? {
            meta ?: return null
            meta.rawTitle?.takeIf { it.isNotBlank() }?.let { return it }
            val title = meta.title?.trim().takeUnless { it.isNullOrBlank() } ?: return null
            val artist = meta.artist?.trim().takeUnless { it.isNullOrBlank() }
            return if (artist != null) "$artist - $title" else title
        }

        private fun clearStreamTitle() = states.update {
            val previous = it.metadata ?: return@update it
            if (!RecognizedTitlePolicy.stationMayClear(previous)) return@update it
            it.copy(metadata = previous.copy(title = null, artist = null, rawTitle = null, albumArtUrl = null))
        }

        private fun applyStreamTitle(raw: String) {
            val stationName = states.value.currentStation?.name
            if (raw.equals(stationName, ignoreCase = true)) return
            if (!RecognizedTitlePolicy.stationTextReplaces(states.value.metadata, raw, stationName)) return
            val parts = StreamTitleParser.split(raw) ?: return
            states.update {
                val previous = it.metadata ?: StreamMetadata()
                if (previous.title == parts.title && previous.artist == parts.artist) {
                    it.copy(metadata = previous.copy(rawTitle = raw))
                } else {
                    it.copy(metadata = previous.copy(title = parts.title, artist = parts.artist, rawTitle = raw, albumArtUrl = null))
                }
            }
        }

        /** Like the player's ICY path: copies the previous metadata with the new song. */
        fun streamTitle(artist: String, title: String) = icy("$artist - $title")

        fun clearStreamTitleNow() = clearStreamTitle()

        val meta get() = states.value.metadata
    }

    @Test
    fun `recognized song shows when the station sends no title and reaches the history`() = runTest {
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
        h.clearStreamTitleNow()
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
    fun `station title replaces a recognized one and drops the mark`() = runTest {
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
    fun `song recognized before switching station is not used`() = runTest {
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
    fun `recognized song expires`() = runTest {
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
    fun `turning the opt-in off clears the recognized song`() = runTest {
        val h = Harness(this, bob)
        runCurrent()
        h.recognize("Bohemian Rhapsody", "Queen", testScheduler.currentTime)
        runCurrent()
        h.source.clear()
        runCurrent()
        assertNull(h.meta?.title)
    }

    @Test
    fun `station name and empty titles do not make a recognized song flicker`() = runTest {
        val h = Harness(this, bob)
        runCurrent()
        h.recognize("Bohemian Rhapsody", "Queen", testScheduler.currentTime)
        runCurrent()
        assertTrue(h.meta!!.isRecognized)
        h.history.clear()

        // Two minutes of fillers, as many stations send them between songs.
        repeat(12) { i ->
            h.icy(if (i % 2 == 0) "" else "Radio Bob")
            advanceTimeBy(10_000)
            runCurrent()
        }
        h.icy("Radio Bob - Die besten Hits")
        advanceTimeBy(30_000)
        runCurrent()

        assertTrue(h.history.isNotEmpty() || h.meta!!.isRecognized)
        h.history.forEach { meta ->
            assertEquals("Bohemian Rhapsody", meta?.title)
            assertTrue(meta!!.isRecognized)
        }
        assertEquals("Bohemian Rhapsody", h.meta?.title)

        // A real song from the station takes over at once.
        h.icy("AC/DC - Thunderstruck")
        runCurrent()
        assertEquals("Thunderstruck", h.meta?.title)
        assertFalse(h.meta!!.isRecognized)
    }

    @Test
    fun `a recognized title removed by someone else is not put back`() = runTest {
        val h = Harness(this, bob)
        runCurrent()
        h.recognize("Bohemian Rhapsody", "Queen", testScheduler.currentTime)
        runCurrent()
        // E.g. a metadata path that copies the flag but drops the fields.
        h.states.update { it.copy(metadata = it.metadata?.copy(title = null, artist = null)) }
        runCurrent()
        advanceTimeBy(120_000)
        runCurrent()
        assertNull(h.meta?.title)
        assertFalse(h.meta!!.isRecognized)
    }
}
