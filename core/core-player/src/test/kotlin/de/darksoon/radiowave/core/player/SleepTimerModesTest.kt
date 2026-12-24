// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.StreamMetadata
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.coordination.PlaybackSource
import de.darksoon.radiowave.core.player.visualizer.AudioVisualizerTap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SleepTimerModesTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = PlaybackTestSettings()
    private val stations = PlaybackTestStations()
    private val station = Station(uuid = "a", name = "A", streamUrl = "https://example.test/a")
    private val otherStation = Station(uuid = "b", name = "B", streamUrl = "https://example.test/b")
    private val coordinator = PlaybackCoordinator()
    private val controller = PlayerControllerImpl(
        context, stations, settings, FakeCoverArtRepository(), AudioVisualizerTap(), PlaybackCoordinator(),
    )

    private fun manager() = RadioPlayerManager(controller, StreamQualityResolver(stations, settings), coordinator)

    private fun playing(station: Station = this.station, title: String? = null, artist: String? = null) =
        PlayerState(
            currentStation = station,
            isPlaying = true,
            metadata = if (title == null && artist == null) null else StreamMetadata(title = title, artist = artist),
        )

    private fun TestScope.advance(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test fun `track end stops shortly after the next title change`() = runTest {
        val manager = manager()
        try {
            controller.testSetPlayerState(playing(title = "Song 1", artist = "Band"))
            assertTrue(manager.setSleepTimerUntilTrackEnd())
            runCurrent()
            assertEquals(SleepTimerMode.END_OF_TRACK, manager.sleepTimerMode.value)
            assertNotNull(manager.sleepTimerEndsAtElapsedMs.value)

            advance(5 * 60_000L)
            assertNotNull(manager.playerState.value.currentStation)

            controller.testSetPlayerState(playing(title = "Song 2", artist = "Band"))
            runCurrent()
            // Short fade first, the radio still plays.
            advance(RadioPlayerManager.TRACK_END_FADE_MS - 500)
            assertNotNull(manager.playerState.value.currentStation)
            assertEquals(SleepTimerMode.END_OF_TRACK, manager.sleepTimerMode.value)

            advance(1_000)
            assertNull(manager.playerState.value.currentStation)
            assertNull(manager.sleepTimerMode.value)
            assertNull(manager.sleepTimerEndsAtElapsedMs.value)
        } finally { manager.release() }
    }

    @Test fun `track end ends at once when the radio is stopped and never pauses a podcast`() = runTest {
        val manager = manager()
        val paused = mutableListOf<PlaybackSource>()
        coordinator.registerPauser(PlaybackSource.PODCAST) { paused += PlaybackSource.PODCAST }
        try {
            controller.testSetPlayerState(playing(title = "Song 1"))
            assertTrue(manager.setSleepTimerUntilTrackEnd())
            runCurrent()

            controller.testSetPlayerState(PlayerState())
            runCurrent()
            assertNull(manager.sleepTimerMode.value)
            assertNull(manager.sleepTimerEndsAtElapsedMs.value)

            advance(RadioPlayerManager.TRACK_END_CAP_MS + 60_000L)
            assertTrue(paused.isEmpty())
        } finally { manager.release() }
    }

    @Test fun `track end stops only the radio, not a podcast`() = runTest {
        val manager = manager()
        val paused = mutableListOf<PlaybackSource>()
        coordinator.registerPauser(PlaybackSource.PODCAST) { paused += PlaybackSource.PODCAST }
        try {
            controller.testSetPlayerState(playing(title = "Song 1"))
            assertTrue(manager.setSleepTimerUntilTrackEnd())
            runCurrent()
            controller.testSetPlayerState(playing(title = "Song 2"))
            advance(RadioPlayerManager.TRACK_END_FADE_MS + 1_000)

            assertNull(manager.playerState.value.currentStation)
            assertTrue(paused.isEmpty())
        } finally { manager.release() }
    }

    @Test fun `track end cap with the radio paused only ends the timer`() = runTest {
        val manager = manager()
        val paused = mutableListOf<PlaybackSource>()
        coordinator.registerPauser(PlaybackSource.PODCAST) { paused += PlaybackSource.PODCAST }
        try {
            controller.testSetPlayerState(playing(title = "Song 1"))
            assertTrue(manager.setSleepTimerUntilTrackEnd())
            runCurrent()
            // A podcast took over: the radio is paused, its station stays loaded.
            controller.testSetPlayerState(playing(title = "Song 1").copy(isPlaying = false))
            advance(RadioPlayerManager.TRACK_END_CAP_MS + 1_000)

            assertNull(manager.sleepTimerMode.value)
            assertEquals(station, manager.playerState.value.currentStation)
            assertTrue(paused.isEmpty())
        } finally { manager.release() }
    }

    @Test fun `track end is refused without a stream title`() = runTest {
        val manager = manager()
        try {
            controller.testSetPlayerState(playing())
            assertFalse(RadioPlayerManager.canSleepUntilTrackEnd(manager.playerState.value))
            assertFalse(manager.setSleepTimerUntilTrackEnd())
            assertNull(manager.sleepTimerMode.value)
            assertNull(manager.sleepTimerEndsAtElapsedMs.value)

            controller.testSetPlayerState(playing(title = "  ", artist = ""))
            assertFalse(manager.setSleepTimerUntilTrackEnd())
            assertNull(manager.sleepTimerMode.value)
        } finally { manager.release() }
    }

    @Test fun `track end offered only with a station and a title`() {
        assertFalse(RadioPlayerManager.canSleepUntilTrackEnd(PlayerState()))
        assertFalse(
            RadioPlayerManager.canSleepUntilTrackEnd(PlayerState(metadata = StreamMetadata(title = "Song"))),
        )
        assertTrue(RadioPlayerManager.canSleepUntilTrackEnd(playing(title = "Song")))
        assertTrue(RadioPlayerManager.canSleepUntilTrackEnd(playing(artist = "Only artist")))
    }

    @Test fun `track end stops at the safety cap when the title never changes`() = runTest {
        val manager = manager()
        try {
            controller.testSetPlayerState(playing(title = "Endless mix"))
            assertTrue(manager.setSleepTimerUntilTrackEnd())
            runCurrent()

            advance(RadioPlayerManager.TRACK_END_CAP_MS - 1_000)
            assertNotNull(manager.playerState.value.currentStation)
            assertEquals(SleepTimerMode.END_OF_TRACK, manager.sleepTimerMode.value)

            advance(2_000)
            assertNull(manager.playerState.value.currentStation)
            assertNull(manager.sleepTimerMode.value)
        } finally { manager.release() }
    }

    @Test fun `cancelling the track end timer keeps the radio playing`() = runTest {
        val manager = manager()
        try {
            controller.testSetPlayerState(playing(title = "Song 1"))
            assertTrue(manager.setSleepTimerUntilTrackEnd())
            runCurrent()
            // What the alarm does when it fires.
            manager.setSleepTimer(null)
            assertNull(manager.sleepTimerMode.value)

            controller.testSetPlayerState(playing(title = "Song 2"))
            advance(RadioPlayerManager.TRACK_END_CAP_MS + 60_000L)
            assertEquals(station, manager.playerState.value.currentStation)
        } finally { manager.release() }
    }

    @Test fun `a gap without title or the same title again does not end the track`() = runTest {
        val manager = manager()
        try {
            controller.testSetPlayerState(playing(title = "Song 1"))
            assertTrue(manager.setSleepTimerUntilTrackEnd())
            runCurrent()
            controller.testSetPlayerState(playing())
            runCurrent()
            controller.testSetPlayerState(playing(title = "Song 1"))
            advance(60_000L)
            assertEquals(station, manager.playerState.value.currentStation)
            assertEquals(SleepTimerMode.END_OF_TRACK, manager.sleepTimerMode.value)
        } finally { manager.release() }
    }

    @Test fun `switching the station makes its title the new reference`() = runTest {
        val manager = manager()
        try {
            controller.testSetPlayerState(playing(title = "Song 1"))
            assertTrue(manager.setSleepTimerUntilTrackEnd())
            runCurrent()
            controller.testSetPlayerState(playing(station = otherStation, title = "Other song"))
            advance(60_000L)
            assertEquals(otherStation, manager.playerState.value.currentStation)

            controller.testSetPlayerState(playing(station = otherStation, title = "Next song"))
            advance(RadioPlayerManager.TRACK_END_FADE_MS + 1_000)
            assertNull(manager.playerState.value.currentStation)
        } finally { manager.release() }
    }

    @Test fun `extending a track end timer turns it into a plain timer`() = runTest {
        val manager = manager()
        try {
            controller.testSetPlayerState(playing(title = "Song 1"))
            assertTrue(manager.setSleepTimerUntilTrackEnd())
            runCurrent()
            manager.extendSleepTimer(15)
            runCurrent()
            assertEquals(SleepTimerMode.DURATION, manager.sleepTimerMode.value)

            // A title change no longer stops it.
            controller.testSetPlayerState(playing(title = "Song 2"))
            advance(60_000L)
            assertEquals(station, manager.playerState.value.currentStation)
        } finally { manager.release() }
    }

    @Test fun `duration timer reports its mode`() = runTest {
        val manager = manager()
        try {
            manager.setSleepTimer(30)
            assertEquals(SleepTimerMode.DURATION, manager.sleepTimerMode.value)
            manager.setSleepTimer(null)
            assertNull(manager.sleepTimerMode.value)
            assertNull(manager.sleepTimerEndsAtElapsedMs.value)
        } finally { manager.release() }
    }

    @Test fun `episode end pauses everything and clears the timer`() = runTest {
        val manager = manager()
        val paused = mutableListOf<PlaybackSource>()
        coordinator.registerPauser(PlaybackSource.PODCAST) { paused += PlaybackSource.PODCAST }
        try {
            manager.setSleepTimerUntilEpisodeEnd()
            assertEquals(SleepTimerMode.END_OF_EPISODE, manager.sleepTimerMode.value)
            assertNull(manager.sleepTimerEndsAtElapsedMs.value)

            coordinator.onEpisodeEnded()
            assertNull(manager.sleepTimerMode.value)
            assertEquals(listOf(PlaybackSource.PODCAST), paused)
        } finally { manager.release() }
    }

    @Test fun `episode end without that timer changes nothing`() = runTest {
        val manager = manager()
        val paused = mutableListOf<PlaybackSource>()
        coordinator.registerPauser(PlaybackSource.PODCAST) { paused += PlaybackSource.PODCAST }
        try {
            coordinator.onEpisodeEnded()
            assertTrue(paused.isEmpty())

            manager.setSleepTimer(30)
            coordinator.onEpisodeEnded()
            assertEquals(SleepTimerMode.DURATION, manager.sleepTimerMode.value)
            assertTrue(paused.isEmpty())
        } finally { manager.release() }
    }

    @Test fun `cancelling the episode end timer ignores the later end`() = runTest {
        val manager = manager()
        val paused = mutableListOf<PlaybackSource>()
        coordinator.registerPauser(PlaybackSource.PODCAST) { paused += PlaybackSource.PODCAST }
        try {
            manager.setSleepTimerUntilEpisodeEnd()
            manager.setSleepTimer(null)
            coordinator.onEpisodeEnded()
            assertNull(manager.sleepTimerMode.value)
            assertTrue(paused.isEmpty())
        } finally { manager.release() }
    }

    @Test fun `pausing the episode drops the episode end timer`() = runTest {
        val manager = manager()
        val paused = mutableListOf<PlaybackSource>()
        coordinator.registerPauser(PlaybackSource.PODCAST) { paused += PlaybackSource.PODCAST }
        try {
            manager.setSleepTimerUntilEpisodeEnd()
            coordinator.onEpisodePaused()
            assertNull(manager.sleepTimerMode.value)
            assertTrue(paused.isEmpty())

            // A later end of the (resumed) episode does nothing any more.
            coordinator.onEpisodeEnded()
            assertTrue(paused.isEmpty())
        } finally { manager.release() }
    }

    @Test fun `episode pause does not touch other timers`() = runTest {
        val manager = manager()
        try {
            manager.setSleepTimer(30)
            coordinator.onEpisodePaused()
            assertEquals(SleepTimerMode.DURATION, manager.sleepTimerMode.value)
        } finally { manager.release() }
    }

    @Test fun `a duration timer replaces the episode end timer`() = runTest {
        val manager = manager()
        try {
            manager.setSleepTimerUntilEpisodeEnd()
            manager.setSleepTimer(15)
            assertEquals(SleepTimerMode.DURATION, manager.sleepTimerMode.value)
            assertNotNull(manager.sleepTimerEndsAtElapsedMs.value)
        } finally { manager.release() }
    }
}

class TrackChangeDetectorTest {
    private val a = Station(uuid = "a", name = "A", streamUrl = "https://example.test/a")
    private val b = Station(uuid = "b", name = "B", streamUrl = "https://example.test/b")

    private fun state(station: Station?, title: String?, artist: String? = null) =
        PlayerState(currentStation = station, metadata = StreamMetadata(title = title, artist = artist))

    @Test fun `different title of the same station is a change`() {
        val detector = TrackChangeDetector("a", RadioPlayerManager.trackKey(state(a, "One")))
        assertFalse(detector.hasChanged(state(a, "One")))
        assertTrue(detector.hasChanged(state(a, "Two")))
    }

    @Test fun `artist change alone is a change, whitespace is not`() {
        val detector = TrackChangeDetector("a", RadioPlayerManager.trackKey(state(a, "Song", "X")))
        assertFalse(detector.hasChanged(state(a, " Song ", "X ")))
        assertTrue(detector.hasChanged(state(a, "Song", "Y")))
    }

    @Test fun `missing title is ignored`() {
        val detector = TrackChangeDetector("a", RadioPlayerManager.trackKey(state(a, "One")))
        assertFalse(detector.hasChanged(state(a, null)))
        assertFalse(detector.hasChanged(state(a, "")))
        assertFalse(detector.hasChanged(state(a, "One")))
    }

    @Test fun `new station resets the reference, also to its first title`() {
        val detector = TrackChangeDetector("a", RadioPlayerManager.trackKey(state(a, "One")))
        assertFalse(detector.hasChanged(state(b, null)))
        // First title of the new station becomes the reference.
        assertFalse(detector.hasChanged(state(b, "B1")))
        assertTrue(detector.hasChanged(state(b, "B2")))
    }

    private fun recognized(station: Station?, title: String, artist: String) =
        PlayerState(currentStation = station, metadata = StreamMetadata(title = title, artist = artist, isRecognized = true))

    @Test fun `same song in another spelling is no change`() {
        val detector = TrackChangeDetector("a", RadioPlayerManager.trackKey(state(a, "Bohemian Rhapsody", "Queen")))
        assertFalse(detector.hasChanged(state(a, "BOHEMIAN  RHAPSODY", "queen")))
        assertTrue(detector.hasChanged(state(a, "Under Pressure", "Queen")))
    }

    @Test fun `switch between recognized and station title only moves the reference`() {
        val start = recognized(a, "Bohemian Rhapsody", "Queen")
        val detector = TrackChangeDetector("a", RadioPlayerManager.trackKey(start), referenceRecognized = true)
        // The station now sends the same song in its own spelling: no change.
        assertFalse(detector.hasChanged(state(a, "Bohemian Rhapsody (Remastered 2011)", "Queen")))
        assertFalse(detector.hasChanged(state(a, "Bohemian Rhapsody (Remastered 2011)", "Queen")))
        // The station's next song is.
        assertTrue(detector.hasChanged(state(a, "Thunderstruck", "AC/DC")))
    }

    @Test fun `next recognized song is a change`() {
        val start = recognized(a, "Bohemian Rhapsody", "Queen")
        val detector = TrackChangeDetector("a", RadioPlayerManager.trackKey(start), referenceRecognized = true)
        assertFalse(detector.hasChanged(start))
        assertTrue(detector.hasChanged(recognized(a, "Under Pressure", "Queen & David Bowie")))
    }

    @Test fun `stopped radio is not a track change`() {
        val detector = TrackChangeDetector("a", RadioPlayerManager.trackKey(state(a, "One")))
        assertFalse(detector.hasChanged(state(null, null)))
    }

    @Test fun `jumping to another moment only moves the reference`() {
        val detector = TrackChangeDetector("a", RadioPlayerManager.trackKey(state(a, "One")))
        assertFalse(detector.hasChanged(state(a, "Earlier").copy(jumpCount = 1)))
        assertFalse(detector.hasChanged(state(a, "Earlier").copy(jumpCount = 1)))
        // The song after it does end the timer.
        assertTrue(detector.hasChanged(state(a, "One").copy(jumpCount = 1)))
    }
}
