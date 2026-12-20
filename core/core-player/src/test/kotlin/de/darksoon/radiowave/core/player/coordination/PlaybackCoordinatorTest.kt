// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.coordination

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackCoordinatorTest {

    @Test fun `starting one source pauses only the others`() {
        val coordinator = PlaybackCoordinator()
        val paused = mutableListOf<PlaybackSource>()
        coordinator.registerPauser(PlaybackSource.RADIO) { paused += PlaybackSource.RADIO }
        coordinator.registerPauser(PlaybackSource.PODCAST) { paused += PlaybackSource.PODCAST }

        coordinator.onPlaybackStarting(PlaybackSource.RADIO)
        assertEquals(listOf(PlaybackSource.PODCAST), paused)

        paused.clear()
        coordinator.onPlaybackStarting(PlaybackSource.PODCAST)
        assertEquals(listOf(PlaybackSource.RADIO), paused)
    }

    @Test fun `unregistered or failing pausers are harmless`() {
        val coordinator = PlaybackCoordinator()
        coordinator.registerPauser(PlaybackSource.PODCAST) { error("boom") }
        coordinator.onPlaybackStarting(PlaybackSource.RADIO)
        coordinator.unregisterPauser(PlaybackSource.PODCAST)
        coordinator.onPlaybackStarting(PlaybackSource.RADIO)
    }

    @Test fun `pauseAll pauses everything but the excluded source`() {
        val coordinator = PlaybackCoordinator()
        val paused = mutableListOf<PlaybackSource>()
        coordinator.registerPauser(PlaybackSource.RADIO) { paused += PlaybackSource.RADIO }
        coordinator.registerPauser(PlaybackSource.PODCAST) { paused += PlaybackSource.PODCAST }
        coordinator.pauseAll(except = PlaybackSource.RADIO)
        assertEquals(listOf(PlaybackSource.PODCAST), paused)
        paused.clear()
        coordinator.pauseAll()
        assertEquals(setOf(PlaybackSource.RADIO, PlaybackSource.PODCAST), paused.toSet())
    }

    @Test fun `episode events reach the listener until it is removed`() {
        val coordinator = PlaybackCoordinator()
        val events = mutableListOf<Boolean>()
        coordinator.onEpisodeEnded()
        coordinator.setEpisodeListener { events += it }
        coordinator.onEpisodeEnded()
        coordinator.onEpisodePaused()
        coordinator.setEpisodeListener(null)
        coordinator.onEpisodeEnded()
        assertEquals(listOf(true, false), events)
    }

    @Test fun `a radio start pauses the episode, ends an until-episode-end timer and is announced`() {
        // Alarm or radio start in Android Auto while an episode plays: the episode's pauser
        // reports the pause (sleep timer "until the end of the episode" is discarded) and the
        // start listener (Auto service: presentRadio) hears the radio start.
        val coordinator = PlaybackCoordinator()
        val order = mutableListOf<String>()
        coordinator.registerPauser(PlaybackSource.PODCAST) {
            order += "podcast paused"
            coordinator.onEpisodePaused()
        }
        coordinator.registerPauser(PlaybackSource.RADIO) { order += "radio paused" }
        coordinator.setEpisodeListener { ended -> order += "episode ended=$ended" }
        coordinator.addStartListener { order += "started $it" }

        coordinator.onPlaybackStarting(PlaybackSource.RADIO)

        assertEquals(listOf("podcast paused", "episode ended=false", "started RADIO"), order)
    }

    @Test fun `the last started source is remembered and listeners hear about every start`() {
        val memory = SharedPreferencesPlaybackSourceMemory(ApplicationProvider.getApplicationContext())
        val coordinator = PlaybackCoordinator(memory)
        val heard = mutableListOf<PlaybackSource>()
        val listener = PlaybackCoordinator.StartListener { heard += it }
        coordinator.addStartListener(listener)

        assertNull(coordinator.lastSource())
        coordinator.onPlaybackStarting(PlaybackSource.PODCAST)
        assertEquals(PlaybackSource.PODCAST, coordinator.lastSource())
        coordinator.onPlaybackStarting(PlaybackSource.RADIO)
        assertEquals(listOf(PlaybackSource.PODCAST, PlaybackSource.RADIO), heard)

        // Survives a new process (fresh objects over the same preferences file).
        val reloaded = PlaybackCoordinator(SharedPreferencesPlaybackSourceMemory(ApplicationProvider.getApplicationContext()))
        assertEquals(PlaybackSource.RADIO, reloaded.lastSource())

        coordinator.removeStartListener(listener)
        coordinator.onPlaybackStarting(PlaybackSource.PODCAST)
        assertEquals(2, heard.size)
    }

    @Test fun `without memory nothing is remembered`() {
        val coordinator = PlaybackCoordinator()
        coordinator.onPlaybackStarting(PlaybackSource.PODCAST)
        assertNull(coordinator.lastSource())
    }

    @Test fun `stored source names parse back`() {
        PlaybackSource.entries.forEach { assertEquals(it, PlaybackSource.parse(it.name)) }
        assertNull(PlaybackSource.parse("TV"))
        assertNull(PlaybackSource.parse(null))
    }
}
