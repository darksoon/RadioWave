// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import de.darksoon.radiowave.core.model.RecognizedTitlePolicy.Decision
import de.darksoon.radiowave.core.model.RecognizedTitlePolicy.MAX_AGE_MS
import de.darksoon.radiowave.core.model.RecognizedTitlePolicy.STREAM_QUIET_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognizedTitlePolicyTest {

    private val station = Station(uuid = "s1", name = "Radio Bob", streamUrl = "https://bob.example/live")
    private val song = RecognizedTrack(title = "Bohemian Rhapsody", artist = "Queen", recognizedAtMs = 100_000L)

    private fun playing(meta: StreamMetadata? = null) =
        PlayerState(currentStation = station, isPlaying = true, metadata = meta)

    private fun decide(
        state: PlayerState,
        track: RecognizedTrack? = song,
        shown: RecognizedTrack? = null,
        stationSinceMs: Long? = 0L,
        lastStreamTitleAtMs: Long? = null,
        nowMs: Long = 110_000L,
    ) = RecognizedTitlePolicy.decide(state, track, shown, stationSinceMs, lastStreamTitleAtMs, nowMs)

    @Test
    fun `shows a recognized song when the station sends nothing`() {
        assertEquals(Decision.Show(song), decide(playing()))
    }

    @Test
    fun `station title wins`() {
        val meta = StreamMetadata(title = "Thunderstruck", artist = "AC/DC", rawTitle = "AC/DC - Thunderstruck")
        assertEquals(Decision.None, decide(playing(meta)))
    }

    @Test
    fun `station name or slogan is not a station title`() {
        assertEquals(Decision.Show(song), decide(playing(StreamMetadata(title = "Radio Bob"))))
        assertEquals(Decision.Show(song), decide(playing(StreamMetadata(title = "Die besten Hits", artist = "Radio Bob"))))
        assertEquals(Decision.Show(song), decide(playing(StreamMetadata(albumArtUrl = "https://x.example/a.jpg"))))
    }

    @Test
    fun `waits until the station was quiet for a minute`() {
        val decision = decide(playing(), lastStreamTitleAtMs = 80_000L, nowMs = 110_000L)
        assertEquals(Decision.RecheckAt(80_000L + STREAM_QUIET_MS), decision)
        assertEquals(Decision.Show(song), decide(playing(), lastStreamTitleAtMs = 80_000L, nowMs = 80_000L + STREAM_QUIET_MS))
    }

    @Test
    fun `nothing while not playing`() {
        assertEquals(Decision.None, decide(playing().copy(isPlaying = false)))
        assertEquals(Decision.None, decide(PlayerState(isPlaying = true)))
    }

    @Test
    fun `song recognized before the station started is ignored`() {
        assertEquals(Decision.None, decide(playing(), stationSinceMs = song.recognizedAtMs + 1))
        assertEquals(Decision.None, decide(playing(), stationSinceMs = null))
    }

    @Test
    fun `old recognition is not shown`() {
        assertEquals(Decision.None, decide(playing(), nowMs = song.recognizedAtMs + MAX_AGE_MS + 1))
    }

    @Test
    fun `shown song expires and is cleared`() {
        val shownMeta = RecognizedTitlePolicy.applyTo(null, Decision.Show(song))
        val state = playing(shownMeta)
        assertEquals(Decision.RecheckAt(song.recognizedAtMs + MAX_AGE_MS + 1), decide(state, shown = song))
        assertEquals(Decision.Clear, decide(state, shown = song, nowMs = song.recognizedAtMs + MAX_AGE_MS + 1))
    }

    @Test
    fun `source gone clears the shown song`() {
        val state = playing(RecognizedTitlePolicy.applyTo(null, Decision.Show(song)))
        assertEquals(Decision.Clear, decide(state, track = null, shown = song))
    }

    @Test
    fun `newer recognized song replaces the shown one`() {
        val state = playing(RecognizedTitlePolicy.applyTo(null, Decision.Show(song)))
        val next = RecognizedTrack("Under Pressure", "Queen & David Bowie", recognizedAtMs = 200_000L)
        assertEquals(Decision.Show(next), decide(state, track = next, shown = song, nowMs = 210_000L))
    }

    @Test
    fun `station title written over a recognized one drops the mark`() {
        val shownMeta = RecognizedTitlePolicy.applyTo(null, Decision.Show(song))!!
        // The ICY path copies the previous metadata, so the flag survives with new fields.
        val icy = shownMeta.copy(title = "Thunderstruck", artist = "AC/DC", rawTitle = "AC/DC - Thunderstruck")
        assertEquals(Decision.Unmark, decide(playing(icy), shown = song))
        // Same song confirmed by the station (raw title present): also the station's now.
        val confirmed = shownMeta.copy(rawTitle = "Queen - Bohemian Rhapsody")
        assertEquals(Decision.Unmark, decide(playing(confirmed), shown = song))
        // Unmarked, the station's title then simply wins.
        val unmarked = RecognizedTitlePolicy.applyTo(icy, Decision.Unmark)
        assertFalse(unmarked!!.isRecognized)
        assertEquals("Thunderstruck", unmarked.title)
        assertEquals(Decision.None, decide(playing(unmarked), shown = null))
    }

    @Test
    fun `apply marks and clears`() {
        val withArt = StreamMetadata(albumArtUrl = "https://x.example/a.jpg")
        val shown = RecognizedTitlePolicy.applyTo(withArt, Decision.Show(song))!!
        assertTrue(shown.isRecognized)
        assertEquals("Bohemian Rhapsody", shown.title)
        assertEquals("Queen", shown.artist)
        assertNull(shown.rawTitle)
        assertNull(shown.albumArtUrl)
        // Song history and Spotify button read title/artist like any station title.
        assertEquals(TrackInfo(artist = "Queen", title = "Bohemian Rhapsody"), TrackInfo.fromMetadata(shown, station.name))

        val cleared = RecognizedTitlePolicy.applyTo(shown, Decision.Clear)!!
        assertFalse(cleared.isRecognized)
        assertNull(cleared.title)
        assertNull(cleared.artist)
        assertEquals(shown, RecognizedTitlePolicy.applyTo(shown, Decision.None))
    }

    @Test
    fun `cleared recognized title is taken off and not shown again`() {
        val shownMeta = RecognizedTitlePolicy.applyTo(null, Decision.Show(song))!!
        val cleared = shownMeta.copy(title = null, artist = null)
        assertEquals(Decision.Clear, decide(playing(cleared), shown = song))
        val after = RecognizedTitlePolicy.applyTo(cleared, Decision.Clear)
        assertEquals(Decision.None, RecognizedTitlePolicy.decide(playing(after), song, null, 0L, null, 110_000L, dismissed = song))
        // A newer recognition is shown again.
        val next = song.copy(title = "Under Pressure", recognizedAtMs = 105_000L)
        assertEquals(Decision.Show(next), RecognizedTitlePolicy.decide(playing(after), next, null, 0L, null, 110_000L, dismissed = song))
    }

    @Test
    fun `station fillers do not touch a recognized title, real songs do`() {
        val shownMeta = RecognizedTitlePolicy.applyTo(null, Decision.Show(song))
        assertFalse(RecognizedTitlePolicy.stationMayClear(shownMeta))
        assertTrue(RecognizedTitlePolicy.stationMayClear(StreamMetadata(title = "Song")))
        assertTrue(RecognizedTitlePolicy.stationMayClear(null))

        assertFalse(RecognizedTitlePolicy.stationTextReplaces(shownMeta, "Radio Bob", station.name))
        assertFalse(RecognizedTitlePolicy.stationTextReplaces(shownMeta, "Radio Bob - Die besten Hits", station.name))
        assertTrue(RecognizedTitlePolicy.stationTextReplaces(shownMeta, "AC/DC - Thunderstruck", station.name))
        // Without a recognized title everything goes through the normal path.
        assertTrue(RecognizedTitlePolicy.stationTextReplaces(StreamMetadata(), "Radio Bob - Die besten Hits", station.name))
    }
}
