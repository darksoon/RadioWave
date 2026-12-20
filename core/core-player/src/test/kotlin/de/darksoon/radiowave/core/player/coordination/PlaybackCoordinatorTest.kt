// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.coordination

import org.junit.Assert.assertEquals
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
}
