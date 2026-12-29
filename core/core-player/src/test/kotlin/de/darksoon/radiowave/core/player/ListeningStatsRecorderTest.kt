// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import de.darksoon.radiowave.core.data.repository.ListeningStatsSink
import de.darksoon.radiowave.core.model.ListeningBatch
import de.darksoon.radiowave.core.model.PlayerNotice
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.StreamMetadata
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ListeningStatsRecorderTest {

    private val bob = Station(uuid = "s1", name = "Radio Bob", streamUrl = "https://bob.example/live")
    private val rock = Station(uuid = "s2", name = "Rock Antenne", streamUrl = "https://rock.example/live")
    private val states = MutableStateFlow(PlayerState())
    private val sink = FakeSink()
    private var zone: ZoneId = ZoneOffset.UTC

    /** Wall clock minus elapsed clock; changing it is a change of the system clock. */
    private var wallOffset = millis(2026, 12, 24, 12, 0)

    private fun millis(y: Int, m: Int, d: Int, h: Int, min: Int) =
        LocalDateTime.of(y, m, d, h, min).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).toEpochDay()

    private fun playing(station: Station, artist: String? = null, title: String? = null) = PlayerState(
        currentStation = station,
        isPlaying = true,
        metadata = title?.let { StreamMetadata(it, artist, null, null) },
    )

    private fun TestScope.startRecorder() {
        ListeningStatsRecorder(states, sink, { currentTime }, { wallOffset + currentTime }, { zone })
            .start(backgroundScope)
        runCurrent()
    }

    private fun TestScope.listen(state: PlayerState, ms: Long) {
        states.value = state
        runCurrent()
        advanceTimeBy(ms)
        runCurrent()
    }

    private val totalMs get() = sink.batches.sumOf { batch -> batch.times.sumOf { it.listenedMs } }
    private val plays get() = sink.batches.flatMap { it.songs }.map { it.title }

    @Test
    fun `only audible time counts`() {
        assertNull(ListeningStatsRecorder.heardOf(PlayerState()))
        assertNull(ListeningStatsRecorder.heardOf(PlayerState(currentStation = bob, isBuffering = true)))
        assertNull(ListeningStatsRecorder.heardOf(playing(bob).copy(isMuted = true)))
        assertNull(ListeningStatsRecorder.heardOf(playing(bob).copy(notice = PlayerNotice.SilentStream)))
        assertNull(ListeningStatsRecorder.heardOf(playing(bob.copy(uuid = " "))))
        assertEquals(Heard("s1", "Radio Bob"), ListeningStatsRecorder.heardOf(playing(bob)))
    }

    @Test
    fun `songs need an artist and slogans are no songs`() {
        assertEquals(Heard.Song("Queen", "Bad Guy"), ListeningStatsRecorder.heardOf(playing(bob, "Queen", "Bad Guy"))?.song)
        assertNull(ListeningStatsRecorder.heardOf(playing(bob, null, "Morning Show"))?.song)
        assertNull(ListeningStatsRecorder.heardOf(playing(bob, "Radio Bob", "Best of Rock"))?.song)
    }

    @Test
    fun `playing is counted, pause and buffering are not`() = runTest {
        startRecorder()
        listen(playing(bob), 40_000)
        listen(PlayerState(currentStation = bob, isBuffering = true), 500_000)
        listen(playing(bob), 20_000)
        listen(PlayerState(currentStation = bob), 500_000)

        assertEquals(60_000L, totalMs)
        assertEquals(setOf("s1"), sink.batches.flatMap { it.times }.map { it.stationUuid }.toSet())
    }

    @Test
    fun `saves every few minutes while playing and at the stop`() = runTest {
        startRecorder()
        listen(playing(bob), 10 * 60_000L + 5_000)
        assertTrue("saved so far: $totalMs", totalMs >= 7 * 60_000L)
        assertTrue("writes: ${sink.batches.size}", sink.batches.size <= 4)

        listen(PlayerState(), 0)
        assertEquals(10 * 60_000L + 5_000, totalMs)
    }

    @Test
    fun `station change splits the time`() = runTest {
        startRecorder()
        listen(playing(bob), 30_000)
        listen(playing(rock), 45_000)
        listen(PlayerState(), 0)

        val perStation = sink.batches.flatMap { it.times }.groupBy({ it.stationUuid }, { it.listenedMs }).mapValues { it.value.sum() }
        assertEquals(mapOf("s1" to 30_000L, "s2" to 45_000L), perStation)
    }

    @Test
    fun `nothing is counted while the setting is off and turning it off stops at once`() = runTest {
        sink.enabled.value = false
        startRecorder()
        listen(playing(bob), 300_000)
        assertTrue(sink.batches.isEmpty())

        sink.enabled.value = true
        listen(playing(bob), 90_000)
        sink.enabled.value = false
        listen(playing(bob), 900_000)
        assertEquals(90_000L, totalMs)
    }

    @Test
    fun `deleting everything also drops time not saved yet`() = runTest {
        startRecorder()
        listen(playing(bob, "Queen", "Bad Guy"), 100_000)
        sink.batches.clear()
        sink.clearCount.value++
        runCurrent()
        listen(playing(bob, "Queen", "Bad Guy"), 20_000)
        listen(PlayerState(), 0)

        assertEquals(20_000L, totalMs)
        assertTrue(plays.isEmpty())
    }

    @Test
    fun `midnight splits the time between the days`() = runTest {
        wallOffset = millis(2026, 12, 24, 23, 59)
        startRecorder()
        listen(playing(bob), 150_000)
        listen(PlayerState(), 0)

        val perDay = sink.batches.flatMap { it.times }.groupBy({ it.day }, { it.listenedMs }).mapValues { it.value.sum() }
        assertEquals(mapOf(day(2026, 12, 24) to 60_000L, day(2026, 12, 25) to 90_000L), perDay)
    }

    @Test
    fun `clock and time zone changes never change the duration`() = runTest {
        startRecorder()
        listen(playing(bob), 120_000)
        wallOffset -= 5 * 3_600_000L
        listen(playing(bob), 120_000)
        wallOffset += 3 * 86_400_000L
        listen(playing(bob), 120_000)
        zone = ZoneOffset.ofHours(14)
        listen(playing(bob), 120_000)
        listen(PlayerState(), 0)

        assertEquals(480_000L, totalMs)
    }

    @Test
    fun `a failed save is repeated with the next one`() = runTest {
        startRecorder()
        sink.failing = true
        listen(playing(bob), 60_000)
        listen(PlayerState(), 10_000)
        assertEquals(0L, totalMs)
        sink.failing = false
        listen(playing(bob), 60_000)
        listen(PlayerState(), 0)

        assertEquals(120_000L, totalMs)
    }

    @Test
    fun `a song counts once after half a minute`() = runTest {
        startRecorder()
        listen(playing(bob, "ABBA", "SOS"), 20_000)
        listen(playing(bob, "Queen", "Bad Guy"), 20_000)
        // Short pause and a dropped title: still the same play.
        listen(PlayerState(currentStation = bob), 60_000)
        listen(playing(bob, "QUEEN", "Bad guy"), 20_000)
        listen(playing(bob), 10_000)
        listen(playing(bob, "Queen", "Bad Guy"), 60_000)
        listen(PlayerState(), 0)
        assertEquals(1, plays.size)

        // Heard again much later: a new play.
        listen(PlayerState(), 20 * 60_000L)
        listen(playing(rock, "Queen", "Bad Guy"), 60_000)
        listen(PlayerState(), 0)
        assertEquals(2, plays.size)
    }

    private class FakeSink : ListeningStatsSink {
        override val enabled = MutableStateFlow(true)
        override val clearCount = MutableStateFlow(0)
        val batches = mutableListOf<ListeningBatch>()
        var failing = false

        override suspend fun add(batch: ListeningBatch, clearCount: Int) {
            if (failing) throw IOException("disk full")
            batches += batch
        }
    }
}
