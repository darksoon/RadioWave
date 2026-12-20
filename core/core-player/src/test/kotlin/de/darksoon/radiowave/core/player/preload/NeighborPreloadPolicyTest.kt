// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.preload

import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.preload.NeighborPreloadPolicy.Conditions
import de.darksoon.radiowave.core.player.preload.NeighborPreloadPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NeighborPreloadPolicyTest {

    private val allowed = Conditions(
        settingEnabled = true,
        isPlaying = true,
        onUnmeteredWifi = true,
        powerSaveMode = false,
        thermalModeSetting = false,
        deviceThrottling = false,
    )

    @Test
    fun `allowed on wifi while playing with the setting on`() {
        assertEquals(Decision.ALLOWED, NeighborPreloadPolicy.decide(allowed))
    }

    @Test
    fun `off by default and when the setting is off`() {
        assertEquals(Decision.DISABLED, NeighborPreloadPolicy.decide(allowed.copy(settingEnabled = false)))
    }

    @Test
    fun `never on mobile data or a metered network`() {
        assertEquals(Decision.NOT_ON_WIFI, NeighborPreloadPolicy.decide(allowed.copy(onUnmeteredWifi = false)))
    }

    @Test
    fun `never without playback`() {
        assertEquals(Decision.NOT_PLAYING, NeighborPreloadPolicy.decide(allowed.copy(isPlaying = false)))
    }

    @Test
    fun `not in battery saver`() {
        assertEquals(Decision.POWER_SAVE, NeighborPreloadPolicy.decide(allowed.copy(powerSaveMode = true)))
    }

    @Test
    fun `not in the app's thermal mode nor when the device throttles`() {
        assertEquals(Decision.THERMAL, NeighborPreloadPolicy.decide(allowed.copy(thermalModeSetting = true)))
        assertEquals(Decision.THERMAL, NeighborPreloadPolicy.decide(allowed.copy(deviceThrottling = true)))
    }

    @Test
    fun `the setting is checked first`() {
        val everythingWrong = Conditions(
            settingEnabled = false,
            isPlaying = false,
            onUnmeteredWifi = false,
            powerSaveMode = true,
            thermalModeSetting = true,
            deviceThrottling = true,
        )
        assertEquals(Decision.DISABLED, NeighborPreloadPolicy.decide(everythingWrong))
    }

    private fun station(id: String, url: String = "https://stream.example/$id") = Station(uuid = id, name = id, streamUrl = url)

    @Test
    fun `neighbours are next and previous, wrapping around`() {
        val queue = listOf(station("a"), station("b"), station("c"), station("d"))
        assertEquals(listOf("c", "a"), NeighborPreloadPolicy.neighbors(queue, station("b")).map { it.uuid })
        assertEquals(listOf("b", "d"), NeighborPreloadPolicy.neighbors(queue, station("a")).map { it.uuid })
        assertEquals(listOf("a", "c"), NeighborPreloadPolicy.neighbors(queue, station("d")).map { it.uuid })
    }

    @Test
    fun `at most two neighbours, never the current station`() {
        val two = listOf(station("a"), station("b"))
        assertEquals(listOf("b"), NeighborPreloadPolicy.neighbors(two, station("a")).map { it.uuid })
        val many = (1..10).map { station("s$it") }
        assertTrue(NeighborPreloadPolicy.neighbors(many, station("s5")).size <= NeighborPreloadPolicy.MAX_NEIGHBORS)
        assertEquals(listOf("s6"), NeighborPreloadPolicy.neighbors(many, station("s5"), max = 1).map { it.uuid })
    }

    @Test
    fun `no neighbours when the station isn't in the list or the list is too short`() {
        val queue = listOf(station("a"), station("b"))
        assertTrue(NeighborPreloadPolicy.neighbors(queue, station("x")).isEmpty())
        assertTrue(NeighborPreloadPolicy.neighbors(listOf(station("a")), station("a")).isEmpty())
        assertTrue(NeighborPreloadPolicy.neighbors(emptyList(), station("a")).isEmpty())
    }

    @Test
    fun `the current station is recognised by its stream too, stations without stream are skipped`() {
        val queue = listOf(station("a"), station("broken", url = ""), station("b"), station("c"))
        val playing = Station(uuid = "other-id", name = "a", streamUrl = "https://stream.example/a")
        assertEquals(listOf("b", "c"), NeighborPreloadPolicy.neighbors(queue, playing).map { it.uuid })
    }
}
