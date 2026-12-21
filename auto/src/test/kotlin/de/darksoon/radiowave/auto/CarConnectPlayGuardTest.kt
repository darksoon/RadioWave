// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarConnectPlayGuardTest {

    private var clock = 1_000L
    private val guard = CarConnectPlayGuard(now = { clock }, windowMs = 15_000L)

    @Test
    fun `play right after the car connected is refused while autoplay is off`() {
        guard.onCarConnected()
        clock += 2_000
        assertFalse(guard.allowsResumption(autoPlayOnConnect = false))
    }

    @Test
    fun `play right after connecting is allowed when the user enabled autoplay`() {
        guard.onCarConnected()
        assertTrue(guard.allowsResumption(autoPlayOnConnect = true))
    }

    @Test
    fun `a later play by the driver is allowed`() {
        guard.onCarConnected()
        clock += 15_000
        assertTrue(guard.allowsResumption(autoPlayOnConnect = false))
    }

    @Test
    fun `without a car nothing is blocked`() {
        assertTrue(guard.allowsResumption(autoPlayOnConnect = false))
        guard.onCarConnected()
        guard.onCarDisconnected()
        assertTrue(guard.allowsResumption(autoPlayOnConnect = false))
    }
}
