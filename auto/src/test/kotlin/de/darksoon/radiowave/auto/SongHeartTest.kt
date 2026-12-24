// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.content.Context
import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.SavedTrack
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.StreamMetadata
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SongHeartTest {

    private val bob = Station(uuid = "s1", name = "Radio Bob", streamUrl = "https://bob.example/live")
    private val rock = Station(uuid = "s2", name = "Rock Antenne", streamUrl = "https://rock.example/live")

    private fun state(title: String?, artist: String? = null, station: Station? = bob, recognized: Boolean = false) =
        PlayerState(
            currentStation = station,
            isPlaying = true,
            metadata = StreamMetadata(title = title, artist = artist, isRecognized = recognized),
        )

    private fun saved(title: String, artist: String?) =
        SavedTrack(SavedTracksRepository.idOf(title, artist)!!, title, artist, "Radio Bob", 1L)

    private fun heart(title: String, artist: String?, saved: Boolean = false) =
        SongHeart(SongHeart.songOf(state(title, artist))!!, saved)

    @Test
    fun `only a real song gets a heart`() {
        assertEquals("Waterloo", SongHeart.songOf(state("Waterloo", "ABBA"))?.title)
        assertEquals("Waterloo", SongHeart.songOf(state("Waterloo", "ABBA", recognized = true))?.title)
        assertEquals("Waterloo", SongHeart.songOf(state("Waterloo"))?.title)
        assertNull(SongHeart.songOf(PlayerState(currentStation = bob)))
        assertNull(SongHeart.songOf(state("Waterloo", "ABBA", station = null)))
        assertNull(SongHeart.songOf(state(null)))
        assertNull(SongHeart.songOf(state("  ")))
        assertNull(SongHeart.songOf(state("RADIO BOB")))
        assertNull(SongHeart.songOf(state("die besten Hits", "Radio Bob")))
        assertNull(SongHeart.songOf(state("Nur bei Radio Bob!")))
    }

    @Test
    fun `heart follows title, station and saved songs without extra updates`() = runTest {
        val states = MutableStateFlow(PlayerState())
        val tracks = MutableStateFlow(emptyList<SavedTrack>())
        val seen = mutableListOf<SongHeart?>()
        backgroundScope.launch { SongHeart.changes(states, tracks).collect { seen += it } }
        runCurrent()
        fun show(state: PlayerState) {
            states.value = state
            runCurrent()
        }
        fun store(vararg songs: SavedTrack) {
            tracks.value = songs.toList()
            runCurrent()
        }

        show(state("Waterloo", "ABBA"))
        // Ticks without a new song.
        show(states.value.copy(playedDurationMs = 5_000L, isBuffering = true))
        show(states.value.copy(metadata = states.value.metadata!!.copy(albumArtUrl = "https://c.example/1.jpg")))
        // Another song saved, then this one, then removed (in the app).
        store(saved("Jóga", "Björk"))
        store(saved("waterloo", "Abba"), saved("Jóga", "Björk"))
        store(saved("Jóga", "Björk"))
        // Next title is already saved; then a station change without a title yet.
        show(state("Jóga", "Björk"))
        show(PlayerState(currentStation = rock))

        assertEquals(
            listOf(null, "Waterloo" to false, "Waterloo" to true, "Waterloo" to false, "Jóga" to true, null),
            seen.map { heart -> heart?.let { it.song.title to it.saved } },
        )
    }

    @Test
    fun `unreadable saved songs hide the heart`() = runTest {
        val broken = flow<List<SavedTrack>> { throw IllegalArgumentException("broken") }
        val states = flow { emit(state("Waterloo", "ABBA")) }
        assertEquals(listOf(null), SongHeart.changes(states, broken).toList())
    }

    @Test
    fun `heart comes back once the saved songs are readable again`() = runTest {
        val tracks = MutableStateFlow<List<SavedTrack>?>(null)
        val seen = mutableListOf<SongHeart?>()
        backgroundScope.launch {
            SongHeart.changes(MutableStateFlow(state("Waterloo", "ABBA")), tracks).collect { seen += it }
        }
        runCurrent()
        tracks.value = emptyList()
        runCurrent()
        assertEquals(listOf(null, "Waterloo"), seen.map { it?.song?.title })
    }

    @Test
    fun `button carries its own song and the wanted result`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val empty = SongHeartButton.build(context, heart("Waterloo", "ABBA"))
        assertEquals(CommandButton.ICON_HEART_UNFILLED, empty.icon)
        assertEquals(listOf(CommandButton.SLOT_OVERFLOW), empty.slots.asList())
        assertEquals(SongHeartButton.COMMAND, empty.sessionCommand)
        val tap = SongHeartTap.from(empty.sessionCommand!!.customExtras)!!
        assertEquals(SongHeartTap(heart("Waterloo", "ABBA").song, save = true), tap)

        val filled = SongHeartButton.build(context, heart("Waterloo", null, saved = true))
        assertEquals(CommandButton.ICON_HEART_FILLED, filled.icon)
        val removal = SongHeartTap.from(filled.sessionCommand!!.customExtras)!!
        assertFalse(removal.save)
        assertNull(removal.song.artist)
    }

    @Test
    fun `buttons of two songs are different for Media3`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertNotEquals(
            SongHeartButton.build(context, heart("Waterloo", "ABBA")),
            SongHeartButton.build(context, heart("Jóga", "Björk")),
        )
    }

    @Test
    fun `tap without usable extras is not a tap on a known song`() {
        assertNull(SongHeartTap.from(Bundle.EMPTY))
        assertNull(SongHeartTap.from(SongHeartTap.on(heart("Waterloo", "ABBA")).toBundle().apply { clear() }))
    }

    @Test
    fun `double tap does not undo itself, a later tap does`() {
        var now = 1_000L
        val guard = SongHeartDoubleTapGuard({ now })
        val save = SongHeartTap.on(heart("Waterloo", "ABBA"))
        val remove = SongHeartTap.on(heart("Waterloo", "ABBA", saved = true))

        assertTrue(guard.accept(save))
        now += 100
        assertTrue("same wish again is harmless", guard.accept(save))
        now += 200
        assertFalse(guard.accept(remove))
        assertTrue("another song is never blocked", guard.accept(SongHeartTap.on(heart("Jóga", "Björk"))))
        now += 100
        assertTrue(guard.accept(save))
        now += 700
        assertTrue(guard.accept(remove))
    }
}
