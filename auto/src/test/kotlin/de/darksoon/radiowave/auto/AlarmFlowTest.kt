// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmFlowTest {
    private fun step(phase: AlarmPhase, command: AlarmCommand) = AlarmFlow.step(phase, command)

    @Test fun `armed alarm rings the tone in the foreground service`() {
        val step = step(AlarmPhase.ARMED, AlarmCommand.RING)
        assertEquals(AlarmPhase.RINGING, step.next)
        assertTrue(step.startTone)
        assertFalse(step.endService)
    }

    @Test fun `playing station shows snooze and off and keeps the watchdog in the foreground`() {
        val step = step(AlarmPhase.ARMED, AlarmCommand.PLAYING)
        assertEquals(AlarmPhase.PLAYING, step.next)
        assertTrue(step.showPlaying)
        assertFalse(step.endService)
        assertFalse(step.removeNotification)
        assertFalse(step.restoreVolume)
    }

    @Test fun `stream lost during the watch rings the fallback tone`() {
        val step = step(AlarmPhase.PLAYING, AlarmCommand.RING)
        assertEquals(AlarmPhase.RINGING, step.next)
        assertTrue(step.startTone)
        assertFalse(step.endService)
        assertFalse(step.restoreVolume)
    }

    @Test fun `end of the watch leaves the foreground with the plain notification`() {
        val step = step(AlarmPhase.PLAYING, AlarmCommand.WATCH_END)
        assertEquals(AlarmPhase.PLAYING, step.next)
        assertTrue(step.showPlaying)
        assertTrue(step.endService)
        assertFalse(step.removeNotification)
    }

    @Test fun `alarm ended by the receiver ends the watchdog`() {
        val step = step(AlarmPhase.PLAYING, AlarmCommand.ENDED_ELSEWHERE)
        assertEquals(AlarmPhase.IDLE, step.next)
        assertTrue(step.endService)
        assertFalse(step.restoreVolume)
        assertFalse(step.stopRadio)
    }

    @Test fun `disarm and timeout while starting give the volume back`() {
        for (command in listOf(AlarmCommand.DISARM, AlarmCommand.TIMEOUT)) {
            val step = step(AlarmPhase.ARMED, command)
            assertEquals(AlarmPhase.IDLE, step.next)
            assertTrue(step.restoreVolume)
            assertTrue(step.removeNotification)
            assertTrue(step.endService)
        }
    }

    @Test fun `snooze while starting does nothing`() {
        assertEquals(AlarmStep(AlarmPhase.ARMED), step(AlarmPhase.ARMED, AlarmCommand.SNOOZE))
    }

    @Test fun `snooze from the ringing tone stops it, keeps the volume record`() {
        val step = step(AlarmPhase.RINGING, AlarmCommand.SNOOZE)
        assertEquals(AlarmPhase.IDLE, step.next)
        assertTrue(step.stopTone)
        assertTrue(step.snooze)
        assertFalse(step.restoreVolume)
        assertFalse(step.stopRadio)
        assertTrue(step.endService)
    }

    @Test fun `off, swipe and timeout of the ringing tone silence it and restore the volume`() {
        for (command in listOf(AlarmCommand.OFF, AlarmCommand.DISMISS, AlarmCommand.TIMEOUT)) {
            val step = step(AlarmPhase.RINGING, command)
            assertEquals(command.name, AlarmPhase.IDLE, step.next)
            assertTrue(step.stopTone)
            assertTrue(step.restoreVolume)
            assertFalse(step.snooze)
            assertTrue(step.endService)
        }
    }

    @Test fun `snooze while the station plays stops the radio`() {
        val step = step(AlarmPhase.PLAYING, AlarmCommand.SNOOZE)
        assertEquals(AlarmPhase.IDLE, step.next)
        assertTrue(step.stopRadio)
        assertTrue(step.snooze)
        assertTrue(step.removeNotification)
        assertFalse(step.restoreVolume)
        // No service runs in this phase.
        assertFalse(step.endService)
    }

    @Test fun `off while the station plays stops the radio and restores the volume`() {
        val step = step(AlarmPhase.PLAYING, AlarmCommand.OFF)
        assertTrue(step.stopRadio)
        assertTrue(step.restoreVolume)
        assertTrue(step.removeNotification)
        assertFalse(step.snooze)
    }

    @Test fun `swipe or timeout while the station plays keeps the radio but restores the volume`() {
        for (command in listOf(AlarmCommand.DISMISS, AlarmCommand.TIMEOUT)) {
            val step = step(AlarmPhase.PLAYING, command)
            assertEquals(AlarmPhase.IDLE, step.next)
            assertFalse(step.stopRadio)
            assertTrue(step.restoreVolume)
            assertTrue(step.removeNotification)
        }
    }

    @Test fun `idle service only stops itself`() {
        for (command in AlarmCommand.entries) {
            assertEquals(AlarmStep(AlarmPhase.IDLE, endService = true), step(AlarmPhase.IDLE, command))
        }
    }

    @Test fun `ringing ignores a late playing report`() {
        assertEquals(AlarmStep(AlarmPhase.RINGING), step(AlarmPhase.RINGING, AlarmCommand.PLAYING))
    }
}
