// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RewindSettingsTest {
    @Test
    fun `only the offered windows are accepted`() {
        assertEquals(15, AppSettings.sanitizeRewindWindow(15))
        assertEquals(AppSettings.DEFAULT_REWIND_WINDOW, AppSettings.sanitizeRewindWindow(600))
    }

    @Test
    fun `the storage limit holds a window at 320 kbit per second`() {
        assertEquals(listOf(40, 80, 160), AppSettings.REWIND_WINDOWS.map(AppSettings::rewindStorageMegabytes))
        AppSettings.REWIND_WINDOWS.forEach { minutes ->
            assertTrue(AppSettings.rewindStorageMegabytes(minutes) * 1_000_000L >= minutes * 60 * 40_000L)
        }
    }

    @Test
    fun `behind live is zero while live`() {
        val state = RewindState(status = RewindState.Status.READY, startMs = 0L, heardMs = 50_000L, liveMs = 60_000L, isLive = false)
        assertEquals(10_000L, state.behindLiveMs)
        assertTrue(state.canGoBack)
        assertEquals(0L, state.copy(isLive = true).behindLiveMs)
        assertFalse(state.copy(heardMs = 500L).canGoBack)
        assertFalse(RewindState().canGoBack)
    }
}
