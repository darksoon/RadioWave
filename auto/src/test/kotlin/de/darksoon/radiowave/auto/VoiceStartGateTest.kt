// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.model.Station
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceStartGateTest {

    private val swr3 = Station(uuid = "swr3", name = "SWR3", streamUrl = "https://stream.example/swr3")
    private val item = "station:swr3"

    @Test
    fun `play from search starts at once`() {
        val gate = VoiceStartGate()
        gate.offer(swr3, item, nowMs = 0)
        assertEquals(swr3, gate.onInteractionFinished(playWhenReady = true, currentMediaItemId = item, nowMs = 10))
        assertFalse(gate.hasPending())
    }

    @Test
    fun `prepare from search does not play, a later play does`() {
        val gate = VoiceStartGate()
        gate.offer(swr3, item, nowMs = 0)
        assertNull(gate.onInteractionFinished(playWhenReady = false, currentMediaItemId = item, nowMs = 10))
        assertTrue(gate.hasPending())
        // e.g. "Hey Google, play" a minute later
        assertEquals(swr3, gate.onInteractionFinished(playWhenReady = true, currentMediaItemId = item, nowMs = 60_000))
        assertFalse(gate.hasPending())
    }

    @Test
    fun `a pause of the prepared item does not start it`() {
        val gate = VoiceStartGate()
        gate.offer(swr3, item, nowMs = 0)
        assertNull(gate.onInteractionFinished(playWhenReady = false, currentMediaItemId = item, nowMs = 10))
        assertNull(gate.onInteractionFinished(playWhenReady = false, currentMediaItemId = item, nowMs = 20))
        assertTrue(gate.hasPending())
    }

    @Test
    fun `prepare while the radio keeps playing switches through the normal start`() {
        val gate = VoiceStartGate()
        gate.offer(swr3, item, nowMs = 0)
        assertEquals(swr3, gate.onInteractionFinished(playWhenReady = true, currentMediaItemId = item, nowMs = 10))
    }

    @Test
    fun `another selection drops the prepared station`() {
        val gate = VoiceStartGate()
        gate.offer(swr3, item, nowMs = 0)
        assertNull(gate.onInteractionFinished(playWhenReady = true, currentMediaItemId = "station:1live", nowMs = 10))
        assertFalse(gate.hasPending())

        gate.offer(swr3, item, nowMs = 0)
        gate.cancel()
        assertNull(gate.onInteractionFinished(playWhenReady = true, currentMediaItemId = item, nowMs = 10))
    }

    @Test
    fun `an old prepared station is not started any more`() {
        val gate = VoiceStartGate(maxAgeMs = 1_000)
        gate.offer(swr3, item, nowMs = 0)
        assertNull(gate.onInteractionFinished(playWhenReady = true, currentMediaItemId = item, nowMs = 1_001))
        assertFalse(gate.hasPending())
    }

    @Test
    fun `without a voice result nothing happens`() {
        assertNull(VoiceStartGate().onInteractionFinished(playWhenReady = true, currentMediaItemId = item, nowMs = 0))
    }
}
