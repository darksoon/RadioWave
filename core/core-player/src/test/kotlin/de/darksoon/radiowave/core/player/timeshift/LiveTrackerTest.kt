// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTrackerTest {
    private val tracker = LiveTracker()

    @Test
    fun `the normal delay of the stream is not behind live`() {
        assertEquals(0L, tracker.update(12_000L, paused = false))
        assertEquals(0L, tracker.update(20_000L, paused = false))
        assertTrue(tracker.isLive)
        assertEquals(20_000L, tracker.liveDelayMs)
    }

    @Test
    fun `going back counts from the normal delay`() {
        tracker.update(12_000L, paused = false)
        tracker.leaveLive()

        assertEquals(10_000L, tracker.update(22_000L, paused = false))
        assertFalse(tracker.isLive)
    }

    @Test
    fun `a long pause falls behind, a moment does not`() {
        tracker.update(12_000L, paused = false)
        assertEquals(0L, tracker.update(14_000L, paused = true))
        assertTrue(tracker.isLive)
        assertEquals(60_000L, tracker.update(72_000L, paused = true))
        assertFalse(tracker.isLive)
        assertEquals(60_000L, tracker.update(72_000L, paused = false))
    }

    @Test
    fun `catching up or crossing the gap of a pause is live again`() {
        tracker.update(12_000L, paused = false)
        tracker.leaveLive()
        assertEquals(0L, tracker.update(12_500L, paused = false))
        assertTrue(tracker.isLive)

        // Behind because of a pause, not by going back.
        tracker.update(60_000L, paused = true)
        assertFalse(tracker.isLive)
        assertEquals(0L, tracker.update(17_000L, paused = false, afterGap = true))
        assertTrue(tracker.isLive)
        assertEquals(17_000L, tracker.liveDelayMs)
    }

    @Test
    fun `a gap makes nobody live who went back on purpose`() {
        tracker.update(6_000L, paused = false)
        tracker.leaveLive()
        // The connection was lost and came back while the user listened 24 s further back.
        assertEquals(24_000L, tracker.update(30_000L, paused = false, afterGap = true))
        assertFalse(tracker.isLive)
        assertEquals(6_000L, tracker.liveDelayMs)
    }
}
