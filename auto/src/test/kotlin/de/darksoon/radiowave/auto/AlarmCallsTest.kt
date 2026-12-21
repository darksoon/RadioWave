// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.media.AudioManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmCallsTest {
    private val minute = 60_000L

    @Test
    fun `phone calls count, voip communication mode does not`() {
        assertTrue(AlarmCalls.isCall(AudioManager.MODE_IN_CALL))
        assertTrue(AlarmCalls.isCall(AudioManager.MODE_RINGTONE))
        assertFalse(AlarmCalls.isCall(AudioManager.MODE_IN_COMMUNICATION))
        assertFalse(AlarmCalls.isCall(AudioManager.MODE_NORMAL))
    }

    @Test
    fun `tone rings without a call`() {
        assertEquals(ToneAction.RING, AlarmTonePolicy.next(inCall = false, pausedForCall = false, sinceRingStartMs = minute))
    }

    @Test
    fun `a call pauses the tone and keeps it paused`() {
        assertEquals(ToneAction.PAUSE, AlarmTonePolicy.next(inCall = true, pausedForCall = false, sinceRingStartMs = minute))
        assertEquals(ToneAction.STAY_PAUSED, AlarmTonePolicy.next(inCall = true, pausedForCall = true, sinceRingStartMs = 20 * minute))
    }

    @Test
    fun `after a call longer than the old 5 minute timeout the tone rings again`() {
        assertEquals(ToneAction.RESUME, AlarmTonePolicy.next(inCall = false, pausedForCall = true, sinceRingStartMs = 12 * minute))
    }

    @Test
    fun `after a very long call the alarm ends instead of ringing out of the blue`() {
        assertEquals(
            ToneAction.END,
            AlarmTonePolicy.next(inCall = false, pausedForCall = true, sinceRingStartMs = AlarmTonePolicy.MAX_SPAN_MS),
        )
    }
}
