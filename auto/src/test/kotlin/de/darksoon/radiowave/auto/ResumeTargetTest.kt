// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import org.junit.Assert.assertEquals
import org.junit.Test

class ResumeTargetTest {
    private val swr3 = Station(uuid = "swr3", name = "SWR3", streamUrl = "https://example.org/swr3")
    private val last = Station(uuid = "last", name = "Last", streamUrl = "https://example.org/last")

    @Test
    fun pausedStationIsStartedFreshNotToggled() {
        // The case from the emulator: paused in the app, service gone, tile/widget tap.
        val paused = PlayerState(currentStation = swr3, isPlaying = false)
        assertEquals(ResumeTarget.Start(swr3), ResumeTarget.of(paused) { last })
    }

    @Test
    fun fallsBackToLastStationAndReportsNothingWithout() {
        assertEquals(ResumeTarget.Start(last), ResumeTarget.of(PlayerState()) { last })
        assertEquals(ResumeTarget.Nothing, ResumeTarget.of(PlayerState()) { null })
    }

    @Test
    fun runningOrStartingPlaybackIsLeftAlone() {
        listOf(
            PlayerState(currentStation = swr3, isPlaying = true),
            PlayerState(currentStation = swr3, isLoading = true),
            PlayerState(currentStation = swr3, isBuffering = true),
        ).forEach { assertEquals(ResumeTarget.AlreadyActive, ResumeTarget.of(it) { last }) }
    }
}
