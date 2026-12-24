// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ForegroundStartGuardTest {

    private var pending = false
    private var active = false
    private var engaged = false
    private var showing = true

    /** What Media3 did: true = entered the foreground, false = left it. */
    private val media3 = mutableListOf<Boolean>()

    /** Media3's own view of the player, late like its controller. */
    private var media3SeesEngaged = false

    private fun TestScope.guard(): ForegroundStartGuard {
        lateinit var guard: ForegroundStartGuard
        guard = ForegroundStartGuard(
            scope = backgroundScope,
            nowMs = { currentTime },
            startPending = { pending },
            playerActive = { active },
            playerEngaged = { engaged },
            notificationShowing = { showing },
            requestUpdate = { guard.media3Update() },
        )
        return guard
    }

    private fun ForegroundStartGuard.media3Update() {
        if (allowUpdate(media3SeesEngaged)) media3 += media3SeesEngaged
    }

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun `without a start every update passes`() = runTest {
        val guard = guard()
        guard.media3Update()
        media3SeesEngaged = true
        guard.media3Update()
        assertEquals(listOf(false, true), media3)
    }

    @Test
    fun `no update gets through until the player really runs, then Media3 takes over`() = runTest {
        val guard = guard()
        pending = true
        guard.begin()
        guard.media3Update()
        pass(3_000)
        active = true
        guard.media3Update()
        engaged = true
        // The player runs, Media3 does not know yet.
        guard.media3Update()
        pass(ForegroundStartGuard.TICK_MS)
        assertEquals(emptyList<Boolean>(), media3)
        assertTrue(guard.holding)

        media3SeesEngaged = true
        pass(ForegroundStartGuard.TICK_MS)
        assertEquals(listOf(true), media3)
        assertFalse(guard.holding)
        // From here on Media3 is on its own, also with a later pause.
        media3SeesEngaged = false
        guard.media3Update()
        assertEquals(listOf(true, false), media3)
    }

    @Test
    fun `failed start ends soon and lets Media3 leave the foreground`() = runTest {
        val guard = guard()
        pending = true
        guard.begin()
        guard.media3Update()
        pass(5_000)
        assertTrue(guard.holding)
        pending = false
        pass(2 * ForegroundStartGuard.TICK_MS)
        assertFalse(guard.holding)
        assertEquals(listOf(false), media3)
    }

    @Test
    fun `notification removed after a failed start does not come back`() = runTest {
        val guard = guard()
        guard.begin()
        guard.media3Update()
        showing = false
        pass(2 * ForegroundStartGuard.TICK_MS)
        assertFalse(guard.holding)
        assertEquals(emptyList<Boolean>(), media3)
    }

    @Test
    fun `short gap between two attempts keeps holding`() = runTest {
        val guard = guard()
        active = true
        guard.begin()
        pass(ForegroundStartGuard.TICK_MS)
        active = false
        pass(ForegroundStartGuard.TICK_MS)
        active = true
        pass(5_000)
        assertTrue(guard.holding)
    }

    @Test
    fun `endless loading ends at the time limit`() = runTest {
        val guard = guard()
        pending = true
        active = true
        guard.begin()
        guard.media3Update()
        pass(ForegroundStartGuard.MAX_HOLD_MS - ForegroundStartGuard.TICK_MS)
        assertTrue(guard.holding)
        pass(ForegroundStartGuard.TICK_MS)
        assertFalse(guard.holding)
        assertEquals(listOf(false), media3)
    }

    @Test
    fun `newer start begins a new time limit`() = runTest {
        val guard = guard()
        pending = true
        guard.begin()
        pass(ForegroundStartGuard.MAX_HOLD_MS - ForegroundStartGuard.TICK_MS)
        guard.begin()
        pass(ForegroundStartGuard.MAX_HOLD_MS - ForegroundStartGuard.TICK_MS)
        assertTrue(guard.holding)
    }
}
