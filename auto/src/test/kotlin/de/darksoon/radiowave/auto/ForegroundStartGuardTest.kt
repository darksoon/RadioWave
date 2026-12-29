// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ForegroundStartGuardTest {

    private var starting = false
    private var showing = true

    /** Somebody has connected to the session; before that Media3 ignores update requests. */
    private var connected = true
    private var left = 0

    /** Media3's own view: does its controller see a running player? */
    private var media3SeesPlayer = false

    /** What Media3 did: true = entered the foreground, false = left it. */
    private val media3 = mutableListOf<Boolean>()

    private fun TestScope.guard(): ForegroundStartGuard {
        lateinit var guard: ForegroundStartGuard
        guard = ForegroundStartGuard(
            scope = backgroundScope,
            nowMs = { currentTime },
            starting = { starting },
            notificationShowing = { showing },
            requestUpdate = { if (connected) guard.media3Update() },
            leaveForeground = { left++ },
        )
        return guard
    }

    private fun ForegroundStartGuard.media3Update() {
        if (allowUpdate(media3SeesPlayer)) media3 += media3SeesPlayer
    }

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun `without a start from outside every update passes`() = runTest {
        val guard = guard()
        starting = true
        guard.media3Update()
        media3SeesPlayer = true
        guard.media3Update()
        assertEquals(listOf(false, true), media3)
    }

    @Test
    fun `nothing leaves the foreground until Media3 has entered it`() = runTest {
        val guard = guard()
        guard.begin()
        // Right after our startForeground(), before the start is under way.
        guard.media3Update()
        starting = true
        pass(20_000)
        guard.media3Update()
        assertEquals(emptyList<Boolean>(), media3)

        media3SeesPlayer = true
        guard.media3Update()
        // From here on Media3 decides alone, also about a pause during the alarm's fade-in.
        media3SeesPlayer = false
        guard.media3Update()
        assertEquals(listOf(true, false), media3)
    }

    @Test
    fun `failed start catches up and leaves the foreground`() = runTest {
        val guard = guard()
        guard.begin()
        starting = true
        pass(5_000)
        guard.media3Update()
        starting = false
        pass(ForegroundStartGuard.TICK_MS)
        assertEquals(listOf(false), media3)
    }

    @Test
    fun `command nobody looks after leaves the foreground by itself`() = runTest {
        val guard = guard()
        showing = false
        guard.begin(leaveIfUnused = true)
        pass(ForegroundStartGuard.TICK_MS)
        assertEquals(listOf(false), media3)
        pass(ForegroundStartGuard.MAX_HOLD_MS)
        assertEquals("once is enough", listOf(false), media3)
        assertEquals("Media3 did it", 0, left)
    }

    @Test
    fun `without any connection the foreground is left without Media3`() = runTest {
        val guard = guard()
        connected = false
        guard.begin(leaveIfUnused = true)
        assertEquals(0, left)
        pass(ForegroundStartGuard.TICK_MS)
        assertEquals(1, left)
        pass(ForegroundStartGuard.MAX_HOLD_MS)
        assertEquals(1, left)
        assertEquals(emptyList<Boolean>(), media3)
    }

    @Test
    fun `command that leads to playback is left to Media3`() = runTest {
        val guard = guard()
        guard.begin(leaveIfUnused = true)
        media3SeesPlayer = true
        guard.media3Update()
        pass(ForegroundStartGuard.MAX_HOLD_MS)
        assertEquals(listOf(true), media3)
    }

    @Test
    fun `notification removed after a failed start does not come back`() = runTest {
        val guard = guard()
        guard.begin()
        guard.media3Update()
        showing = false
        pass(5_000)
        assertEquals(emptyList<Boolean>(), media3)
    }

    @Test
    fun `start that hangs is let go at the time limit`() = runTest {
        val guard = guard()
        guard.begin()
        starting = true
        guard.media3Update()
        pass(ForegroundStartGuard.MAX_HOLD_MS - 1)
        assertEquals(emptyList<Boolean>(), media3)
        pass(ForegroundStartGuard.TICK_MS)
        assertEquals(listOf(false), media3)
    }
}
