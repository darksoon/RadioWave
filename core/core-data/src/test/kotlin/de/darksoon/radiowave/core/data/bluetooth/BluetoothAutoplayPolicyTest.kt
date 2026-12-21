// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.bluetooth

import de.darksoon.radiowave.core.data.bluetooth.BluetoothAutoplayPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BluetoothAutoplayPolicyTest {
    private val settle = BluetoothAutoplayPolicy.SETTLE_MS
    private val dev = "00:11:22:33:44:55"

    @Test
    fun stableConnectionAfterSettleTime() {
        val debouncer = BluetoothConnectionDebouncer()
        debouncer.connected(dev, at = 1_000)
        assertFalse(debouncer.isStable(dev, connectedAt = 1_000, now = 1_000 + settle - 1, settleMs = settle))
        assertTrue(debouncer.isStable(dev, connectedAt = 1_000, now = 1_000 + settle, settleMs = settle))
    }

    @Test
    fun connectionThatDropsWithinSettleTimeIsIgnored() {
        val debouncer = BluetoothConnectionDebouncer()
        debouncer.connected(dev, at = 1_000)
        debouncer.disconnected(dev, at = 2_500)
        assertFalse(debouncer.isStable(dev, connectedAt = 1_000, now = 1_000 + settle, settleMs = settle))
    }

    @Test
    fun reconnectDuringSettleTimeOnlyCountsTheNewestConnection() {
        val debouncer = BluetoothConnectionDebouncer()
        debouncer.connected(dev, at = 1_000)
        debouncer.disconnected(dev, at = 1_500)
        debouncer.connected(dev, at = 2_000)
        // The first wait ends: it is not the current connection any more.
        assertFalse(debouncer.isStable(dev, connectedAt = 1_000, now = 1_000 + settle, settleMs = settle))
        // The second one survived its settle time (the old disconnect predates it).
        assertTrue(debouncer.isStable(dev, connectedAt = 2_000, now = 2_000 + settle, settleMs = settle))
    }

    @Test
    fun devicesAreTrackedSeparately() {
        val debouncer = BluetoothConnectionDebouncer()
        debouncer.connected(dev, at = 1_000)
        debouncer.disconnected("AA:BB:CC:DD:EE:FF", at = 1_500)
        assertTrue(debouncer.isStable(dev, connectedAt = 1_000, now = 1_000 + settle, settleMs = settle))
    }

    private fun input(
        enabled: Boolean = true,
        allowed: Boolean = true,
        stable: Boolean = true,
        now: Long = 10_000_000,
        lastDevice: String? = null,
        lastAt: Long? = null,
        audio: Boolean = false,
        call: Boolean = false,
        car: Boolean = false,
    ) = BluetoothAutoplayPolicy.Input(
        enabled = enabled,
        deviceAllowed = allowed,
        connectionStable = stable,
        nowWallClock = now,
        address = dev,
        lastStartDevice = lastDevice,
        lastStartAt = lastAt,
        audioAlreadyPlaying = audio,
        callActive = call,
        carMode = car,
    )

    @Test
    fun startsOnlyWhenEverythingFits() {
        assertEquals(Decision.START, BluetoothAutoplayPolicy.decide(input()))
        assertEquals(Decision.DISABLED, BluetoothAutoplayPolicy.decide(input(enabled = false)))
        assertEquals(Decision.DEVICE_NOT_ALLOWED, BluetoothAutoplayPolicy.decide(input(allowed = false)))
        assertEquals(Decision.UNSTABLE_CONNECTION, BluetoothAutoplayPolicy.decide(input(stable = false)))
        assertEquals(Decision.ANDROID_AUTO, BluetoothAutoplayPolicy.decide(input(car = true)))
        assertEquals(Decision.CALL_ACTIVE, BluetoothAutoplayPolicy.decide(input(call = true)))
        assertEquals(Decision.AUDIO_ALREADY_PLAYING, BluetoothAutoplayPolicy.decide(input(audio = true)))
    }

    @Test
    fun cooldownOnlyForTheSameDeviceAndOnlyForAWhile() {
        val now = 10_000_000L
        val cooldown = BluetoothAutoplayPolicy.COOLDOWN_MS
        assertEquals(Decision.COOLDOWN, BluetoothAutoplayPolicy.decide(input(now = now, lastDevice = dev, lastAt = now - 1_000)))
        assertEquals(Decision.START, BluetoothAutoplayPolicy.decide(input(now = now, lastDevice = "other", lastAt = now - 1_000)))
        assertEquals(Decision.START, BluetoothAutoplayPolicy.decide(input(now = now, lastDevice = dev, lastAt = now - cooldown)))
        // Wall clock set back: a "future" last start must not block forever.
        assertEquals(Decision.START, BluetoothAutoplayPolicy.decide(input(now = now, lastDevice = dev, lastAt = now + 60_000)))
    }
}
