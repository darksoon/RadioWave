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
class SongBookmarkTest {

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

    private fun bookmark(title: String, artist: String?, saved: Boolean = false) =
        SongBookmark(SongBookmark.songOf(state(title, artist))!!, saved)

    @Test
    fun `only a real song gets a bookmark`() {
        assertEquals("Waterloo", SongBookmark.songOf(state("Waterloo", "ABBA"))?.title)
        assertEquals("Waterloo", SongBookmark.songOf(state("Waterloo", "ABBA", recognized = true))?.title)
        assertEquals("Waterloo", SongBookmark.songOf(state("Waterloo"))?.title)
        assertNull(SongBookmark.songOf(PlayerState(currentStation = bob)))
        assertNull(SongBookmark.songOf(state("Waterloo", "ABBA", station = null)))
        assertNull(SongBookmark.songOf(state(null)))
        assertNull(SongBookmark.songOf(state("  ")))
        assertNull(SongBookmark.songOf(state("RADIO BOB")))
        assertNull(SongBookmark.songOf(state("die besten Hits", "Radio Bob")))
        assertNull(SongBookmark.songOf(state("Nur bei Radio Bob!")))
    }

    @Test
    fun `bookmark follows title, station and saved songs without extra updates`() = runTest {
        val states = MutableStateFlow(PlayerState())
        val tracks = MutableStateFlow(emptyList<SavedTrack>())
        val seen = mutableListOf<SongBookmark?>()
        backgroundScope.launch { SongBookmark.changes(states, tracks).collect { seen += it } }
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
            seen.map { bookmark -> bookmark?.let { it.song.title to it.saved } },
        )
    }

    @Test
    fun `unreadable saved songs hide the bookmark`() = runTest {
        val broken = flow<List<SavedTrack>> { throw IllegalArgumentException("broken") }
        val states = flow { emit(state("Waterloo", "ABBA")) }
        assertEquals(listOf(null), SongBookmark.changes(states, broken).toList())
    }

    @Test
    fun `bookmark comes back once the saved songs are readable again`() = runTest {
        val tracks = MutableStateFlow<List<SavedTrack>?>(null)
        val seen = mutableListOf<SongBookmark?>()
        backgroundScope.launch {
            SongBookmark.changes(MutableStateFlow(state("Waterloo", "ABBA")), tracks).collect { seen += it }
        }
        runCurrent()
        tracks.value = emptyList()
        runCurrent()
        assertEquals(listOf(null, "Waterloo"), seen.map { it?.song?.title })
    }

    @Test
    fun `button carries its own song and the wanted result`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val empty = SongBookmarkButton.build(context, bookmark("Waterloo", "ABBA"))
        assertEquals(CommandButton.ICON_BOOKMARK_UNFILLED, empty.icon)
        assertEquals(listOf(CommandButton.SLOT_OVERFLOW), empty.slots.asList())
        assertEquals(SongBookmarkButton.COMMAND, empty.sessionCommand)
        val tap = SongBookmarkTap.from(empty.sessionCommand!!.customExtras)!!
        assertEquals(SongBookmarkTap(bookmark("Waterloo", "ABBA").song, save = true), tap)

        val filled = SongBookmarkButton.build(context, bookmark("Waterloo", null, saved = true))
        assertEquals(CommandButton.ICON_BOOKMARK_FILLED, filled.icon)
        val removal = SongBookmarkTap.from(filled.sessionCommand!!.customExtras)!!
        assertFalse(removal.save)
        assertNull(removal.song.artist)
    }

    @Test
    fun `buttons of two songs are different for Media3`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertNotEquals(
            SongBookmarkButton.build(context, bookmark("Waterloo", "ABBA")),
            SongBookmarkButton.build(context, bookmark("Jóga", "Björk")),
        )
    }

    @Test
    fun `tap without usable extras is not a tap on a known song`() {
        assertNull(SongBookmarkTap.from(Bundle.EMPTY))
        assertNull(SongBookmarkTap.from(SongBookmarkTap.on(bookmark("Waterloo", "ABBA")).toBundle().apply { clear() }))
    }

    @Test
    fun `double tap does not undo itself, a later tap does`() {
        var now = 1_000L
        val guard = SongBookmarkDoubleTapGuard({ now })
        val save = SongBookmarkTap.on(bookmark("Waterloo", "ABBA"))
        val remove = SongBookmarkTap.on(bookmark("Waterloo", "ABBA", saved = true))

        assertTrue(guard.accept(save))
        now += 100
        assertTrue("same wish again is harmless", guard.accept(save))
        now += 200
        assertFalse(guard.accept(remove))
        assertTrue("another song is never blocked", guard.accept(SongBookmarkTap.on(bookmark("Jóga", "Björk"))))
        now += 100
        assertTrue(guard.accept(save))
        now += 700
        assertTrue(guard.accept(remove))
    }
}
