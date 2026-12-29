// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.model.PlayerError
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.SavedTrack
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.StreamMetadata
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The gate wired to the bookmark like in the service; every refresh notes the player state it met. */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaButtonsGateTest {

    private val station = Station(uuid = "s1", name = "Radio Bob", streamUrl = "https://bob.example/live")
    private val paused = PlayerState(currentStation = station, metadata = StreamMetadata("Waterloo", "ABBA"))
    private val playing = paused.copy(isPlaying = true)

    // What PlayerControllerImpl publishes in one step at every start.
    private val starting = paused.copy(isLoading = true, isBuffering = true, metadata = null)

    private val states = MutableStateFlow(PlayerState())
    private val tracks = MutableStateFlow(emptyList<SavedTrack>())
    private var bookmark: SongBookmark? = null
    private var car = false
    private var showing = true
    private var startPending = false
    private var recheck: Job? = null
    private var startRecheck: () -> Unit = {}

    /** "phase: title shown by the bookmark" for each refresh. */
    private val refreshes = mutableListOf<String>()

    private val gate = MediaButtonsGate(
        playerState = { states.value },
        startPending = { startPending },
        carConnected = { car },
        notificationShowing = { showing },
        refresh = {
            val state = states.value
            val phase = when {
                state.isPlaying -> "playing"
                state.isLoading || state.isBuffering -> "starting"
                else -> "paused"
            }
            refreshes += "$phase: ${bookmark?.song?.title}${if (bookmark?.saved == true) " saved" else ""}"
        },
        recheckLater = { startRecheck() },
    )

    /** Longer than the service waits before it asks again. */
    private fun TestScope.settle() {
        advanceTimeBy(SETTLE_MS + 1)
        runCurrent()
    }

    private fun TestScope.observe() {
        startRecheck = {
            recheck?.cancel()
            recheck = backgroundScope.launch {
                delay(SETTLE_MS)
                gate.recheck()
            }
        }
        backgroundScope.launch {
            SongBookmark.changes(states, tracks).collect { new ->
                if (new != bookmark) {
                    bookmark = new
                    gate.request()
                }
            }
        }
        backgroundScope.launch { states.collect { gate.onPlayerStateChanged() } }
        runCurrent()
    }

    private fun TestScope.show(state: PlayerState) {
        states.value = state
        runCurrent()
    }

    private fun TestScope.save(title: String, artist: String) {
        tracks.value = listOf(SavedTrack(SavedTracksRepository.idOf(title, artist)!!, title, artist, "Radio Bob", 1L))
        runCurrent()
    }

    @Test
    fun `start after a pause touches the buttons only once the radio plays`() = runTest {
        observe()
        show(playing)
        show(paused)
        assertEquals(listOf("playing: Waterloo"), refreshes)
        refreshes.clear()

        // Widget, tile, alarm: the title goes, and with it the bookmark, before Media3 knows.
        show(starting)
        assertEquals("the bookmark is gone, but nothing was sent", null, bookmark)
        show(starting.copy(isLoading = false))
        assertEquals(emptyList<String>(), refreshes)

        show(starting.copy(isLoading = false, isBuffering = false, isPlaying = true))
        assertEquals(listOf("playing: null"), refreshes)
        show(playing)
        assertEquals(listOf("playing: null", "playing: Waterloo"), refreshes)
    }

    @Test
    fun `player stopped for its new stream in the middle of a start is no pause`() = runTest {
        // Emulator, 24 Dec: the buttons went out right here, and with them the foreground.
        car = true
        observe()
        show(playing)
        show(paused)
        refreshes.clear()
        show(starting)
        // PlayerControllerImpl.restartStream(): stop() reports IDLE before prepare() buffers.
        show(starting.copy(isLoading = false, isBuffering = false))
        show(starting)
        settle()
        assertEquals(emptyList<String>(), refreshes)
        show(playing.copy(metadata = null))
        assertEquals(listOf("playing: null"), refreshes)
    }

    @Test
    fun `not even a connected car or a visible notification opens the gate during a start`() = runTest {
        car = true
        observe()
        show(playing)
        show(paused)
        refreshes.clear()
        show(starting)
        gate.request()
        assertEquals(emptyList<String>(), refreshes)
    }

    private val failed = PlayerState(currentStation = station, error = PlayerError.MobileDataBlocked)

    @Test
    fun `failed start sends the buttons once it is over, not before`() = runTest {
        observe()
        show(playing)
        show(paused)
        refreshes.clear()
        show(starting)
        show(failed)
        assertEquals(emptyList<String>(), refreshes)
        settle()
        assertEquals(listOf("paused: null"), refreshes)
        settle()
        assertEquals("only once", 1, refreshes.size)
    }

    @Test
    fun `widget, alarm or media key finish their own notification first`() = runTest {
        observe()
        show(playing)
        show(paused)
        refreshes.clear()
        // The request holds the foreground before the player shows anything …
        startPending = true
        save("Waterloo", "ABBA")
        settle()
        show(starting)
        // … and still after the error (retries, taking the notification down).
        show(failed)
        repeat(5) { settle() }
        assertEquals(emptyList<String>(), refreshes)

        startPending = false
        settle()
        assertEquals(listOf("paused: null"), refreshes)
    }

    @Test
    fun `retry right after an error is a start again`() = runTest {
        car = true
        observe()
        show(playing)
        show(paused)
        refreshes.clear()
        show(starting)
        show(failed)
        show(starting)
        settle()
        assertEquals(emptyList<String>(), refreshes)
        show(playing.copy(metadata = null))
        assertEquals(listOf("playing: null"), refreshes)
    }

    @Test
    fun `failed start without a visible notification waits, a car gets its buttons`() = runTest {
        showing = false
        observe()
        show(playing)
        show(paused)
        refreshes.clear()
        show(starting)
        // The mobile data lock may also reset the player completely.
        show(PlayerState())
        settle()
        assertEquals(emptyList<String>(), refreshes)

        // Car connects while the station is in error: previous/next are asked for again.
        car = true
        gate.request()
        assertEquals(emptyList<String>(), refreshes)
        settle()
        assertEquals(listOf("paused: null"), refreshes)
    }

    @Test
    fun `station change and rebuffering while listening update at once`() = runTest {
        observe()
        show(playing)
        show(starting)
        show(starting.copy(metadata = StreamMetadata("SOS", "ABBA")))
        assertEquals(listOf("playing: Waterloo", "starting: null", "starting: SOS"), refreshes)
    }

    @Test
    fun `saving while paused leaves a dismissed notification alone until the next start`() = runTest {
        observe()
        show(playing)
        show(paused)
        refreshes.clear()

        showing = false
        save("Waterloo", "ABBA")
        settle()
        assertEquals(emptyList<String>(), refreshes)
        show(playing)
        assertEquals(listOf("playing: Waterloo saved"), refreshes)
    }

    @Test
    fun `saving while paused fills the bookmark where it can be seen`() = runTest {
        observe()
        show(playing)
        show(paused)
        refreshes.clear()

        save("Waterloo", "ABBA")
        settle()
        assertEquals(listOf("paused: Waterloo saved"), refreshes)

        showing = false
        car = true
        tracks.value = emptyList()
        runCurrent()
        settle()
        assertEquals(listOf("paused: Waterloo saved", "paused: Waterloo"), refreshes)
    }

    private companion object {
        const val SETTLE_MS = 500L
    }
}
