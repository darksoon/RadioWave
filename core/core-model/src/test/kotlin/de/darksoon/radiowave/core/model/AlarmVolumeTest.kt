// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlarmVolumeTest {
    @Test
    fun `target is the percentage of the maximum, rounded`() {
        assertEquals(8, AlarmVolume.target(maxVolume = 15, percent = 50))
        assertEquals(15, AlarmVolume.target(maxVolume = 15, percent = 100))
        assertEquals(13, AlarmVolume.target(maxVolume = 25, percent = 50))
        assertEquals(2, AlarmVolume.target(maxVolume = 15, percent = 10))
    }

    @Test
    fun `target is never silent and never above the maximum`() {
        assertEquals(1, AlarmVolume.target(maxVolume = 5, percent = 0))
        assertEquals(1, AlarmVolume.target(maxVolume = 3, percent = 10))
        assertEquals(5, AlarmVolume.target(maxVolume = 5, percent = 250))
        assertEquals(0, AlarmVolume.target(maxVolume = 0, percent = 50))
    }

    @Test
    fun `apply remembers the user's volume and sets the alarm volume`() {
        val saved = AlarmVolume.apply(current = 3, maxVolume = 15, percent = 50, pending = null)
        assertEquals(AlarmVolume.Saved(previous = 3, applied = 8), saved)
    }

    @Test
    fun `apply also lowers a louder volume to the alarm volume`() {
        val saved = AlarmVolume.apply(current = 15, maxVolume = 15, percent = 50, pending = null)
        assertEquals(AlarmVolume.Saved(previous = 15, applied = 8), saved)
    }

    @Test
    fun `after a snooze the volume from before the first alarm is kept`() {
        val first = AlarmVolume.apply(current = 3, maxVolume = 15, percent = 50, pending = null)
        // Snoozed, volume untouched: the second alarm must not remember its own 8 as "before".
        val second = AlarmVolume.apply(current = 8, maxVolume = 15, percent = 50, pending = first)
        assertEquals(AlarmVolume.Saved(previous = 3, applied = 8), second)
        assertEquals(3, AlarmVolume.restoreTo(current = 8, saved = second))
    }

    @Test
    fun `a volume changed during the snooze becomes the one to restore`() {
        val first = AlarmVolume.apply(current = 3, maxVolume = 15, percent = 50, pending = null)
        val second = AlarmVolume.apply(current = 11, maxVolume = 15, percent = 50, pending = first)
        assertEquals(AlarmVolume.Saved(previous = 11, applied = 8), second)
    }

    @Test
    fun `off restores the previous volume while the alarm volume is untouched`() {
        val saved = AlarmVolume.Saved(previous = 3, applied = 8)
        assertEquals(3, AlarmVolume.restoreTo(current = 8, saved = saved))
    }

    @Test
    fun `off keeps a volume the user changed meanwhile`() {
        val saved = AlarmVolume.Saved(previous = 3, applied = 8)
        assertNull(AlarmVolume.restoreTo(current = 10, saved = saved))
        assertNull(AlarmVolume.restoreTo(current = 3, saved = saved))
    }

    @Test
    fun `nothing to restore without a record or when nothing changed`() {
        assertNull(AlarmVolume.restoreTo(current = 8, saved = null))
        assertNull(AlarmVolume.restoreTo(current = 8, saved = AlarmVolume.Saved(previous = 8, applied = 8)))
    }
}
