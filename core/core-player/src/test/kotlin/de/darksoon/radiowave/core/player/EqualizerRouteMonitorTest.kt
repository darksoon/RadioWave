// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EqualizerRouteMonitorTest {
    private var checks = 0

    private fun TestScope.monitor() = EqualizerRouteMonitor(
        scope = backgroundScope,
        intervalMs = 3_000L,
        settleDelayMs = 1_000L,
        check = { checks++ },
    )

    @Test fun `polls only while playing`() = runTest {
        val monitor = monitor()
        monitor.setPlaying(true)
        advanceTimeBy(9_001L)
        assertEquals(1 + 3, checks)

        monitor.setPlaying(false)
        advanceTimeBy(30_000L)
        assertEquals(5, checks)
        assertFalse(monitor.isPolling)
    }

    @Test fun `repeated play events keep a single poll loop`() = runTest {
        val monitor = monitor()
        monitor.setPlaying(true)
        monitor.setPlaying(true)
        advanceTimeBy(3_001L)
        assertEquals(2 + 1, checks)
    }

    @Test fun `route change checks again once the route has settled`() = runTest {
        val monitor = monitor()
        monitor.onRouteChanged()
        assertEquals(1, checks)
        advanceTimeBy(1_001L)
        assertEquals(2, checks)
    }

    @Test fun `stop ends polling and pending settle checks`() = runTest {
        val monitor = monitor()
        monitor.setPlaying(true)
        monitor.onRouteChanged()
        assertTrue(monitor.isPolling)

        monitor.stop()
        runCurrent()
        val before = checks
        advanceTimeBy(30_000L)
        assertEquals(before, checks)
        assertFalse(monitor.isPolling)
    }
}
