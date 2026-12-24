// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.model.PlayerError
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.SavedTrack
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.StreamMetadata
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The gate wired to the heart like in the service; every refresh notes the player state it met. */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaButtonsGateTest {

    private val station = Station(uuid = "s1", name = "Radio Bob", streamUrl = "https://bob.example/live")
    private val paused = PlayerState(currentStation = station, metadata = StreamMetadata("Waterloo", "ABBA"))
    private val playing = paused.copy(isPlaying = true)

    // What PlayerControllerImpl publishes in one step at every start.
    private val starting = paused.copy(isLoading = true, isBuffering = true, metadata = null)

    private val states = MutableStateFlow(PlayerState())
    private val tracks = MutableStateFlow(emptyList<SavedTrack>())
    private var heart: SongHeart? = null
    private var car = false
    private var showing = true

    /** "phase: title shown by the heart" for each refresh. */
    private val refreshes = mutableListOf<String>()

    private val gate = MediaButtonsGate(
        playerState = { states.value },
        carConnected = { car },
        notificationShowing = { showing },
        refresh = {
            val state = states.value
            val phase = when {
                state.isPlaying -> "playing"
                state.isLoading || state.isBuffering -> "starting"
                else -> "paused"
            }
            refreshes += "$phase: ${heart?.song?.title}${if (heart?.saved == true) " saved" else ""}"
        },
    )

    private fun TestScope.observe() {
        backgroundScope.launch {
            SongHeart.changes(states, tracks).collect { new ->
                if (new != heart) {
                    heart = new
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

        // Widget, tile, alarm: the title goes, and with it the heart, before Media3 knows.
        show(starting)
        assertEquals("the heart is gone, but nothing was sent", null, heart)
        show(starting.copy(isLoading = false))
        assertEquals(emptyList<String>(), refreshes)

        show(starting.copy(isLoading = false, isBuffering = false, isPlaying = true))
        assertEquals(listOf("playing: null"), refreshes)
        show(playing)
        assertEquals(listOf("playing: null", "playing: Waterloo"), refreshes)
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

    @Test
    fun `failed start sends nothing`() = runTest {
        observe()
        show(playing)
        show(paused)
        refreshes.clear()
        show(starting)
        show(PlayerState(currentStation = station, error = PlayerError.MobileDataBlocked))
        // The mobile data lock may also reset the player completely.
        show(PlayerState())
        assertEquals(emptyList<String>(), refreshes)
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
        assertEquals(emptyList<String>(), refreshes)
        show(playing)
        assertEquals(listOf("playing: Waterloo saved"), refreshes)
    }

    @Test
    fun `saving while paused fills the heart where it can be seen`() = runTest {
        observe()
        show(playing)
        show(paused)
        refreshes.clear()

        save("Waterloo", "ABBA")
        assertEquals(listOf("paused: Waterloo saved"), refreshes)

        showing = false
        car = true
        tracks.value = emptyList()
        runCurrent()
        assertEquals(listOf("paused: Waterloo saved", "paused: Waterloo"), refreshes)
    }
}
