// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MissedAlarmCheckTest {
    private val minute = 60_000L
    private val hour = 60 * minute

    // Planned at 06:00 (wall) for 07:00, 5 h after boot, boot #12.
    private val plannedWall = 1_800_000_000_000L
    private val plannedElapsed = 5 * hour
    private val trigger = plannedWall + hour
    private val plan = PlannedAlarm(trigger, plannedWall, plannedElapsed, bootCount = 12)

    /** Same boot, wall clock and real time moved on by [sincePlan]. */
    private fun sameBoot(sincePlan: Long, lastFired: Long? = null, p: PlannedAlarm = plan) =
        MissedAlarmCheck.evaluate(p, lastFired, plannedWall + sincePlan, plannedElapsed + sincePlan, 12)

    @Test
    fun `no plan is never missed`() {
        assertNull(MissedAlarmCheck.evaluate(null, null, trigger + hour, plannedElapsed + 2 * hour, 12))
    }

    @Test
    fun `alarm that rang is not missed`() {
        assertNull(sameBoot(2 * hour, lastFired = trigger + 2_000))
    }

    @Test
    fun `ring a little early still counts`() {
        assertNull(sameBoot(2 * hour, lastFired = trigger - 30_000))
    }

    @Test
    fun `ring from the day before does not count`() {
        assertEquals(MissedAlarmReason.NOT_FIRED, sameBoot(2 * hour, lastFired = trigger - 24 * hour))
    }

    @Test
    fun `ring of the next day does not count for this alarm`() {
        assertEquals(MissedAlarmReason.NOT_FIRED, sameBoot(24 * hour, lastFired = trigger + 23 * hour))
    }

    @Test
    fun `alarm not due yet is not missed`() {
        assertNull(sameBoot(30 * minute))
    }

    @Test
    fun `within the grace period after the alarm time it is not missed yet`() {
        // The alarm itself may cold-start the app and re-plan before the ring is recorded.
        assertNull(sameBoot(hour + 2 * minute))
    }

    @Test
    fun `alarm that did not ring is missed`() {
        assertEquals(MissedAlarmReason.NOT_FIRED, sameBoot(hour + 15 * minute))
    }

    @Test
    fun `alarm that could not be registered is reported as not allowed`() {
        val unregistered = plan.copy(registered = false)
        assertEquals(MissedAlarmReason.NOT_ALLOWED, sameBoot(2 * hour, p = unregistered))
    }

    @Test
    fun `very old plan is not reported`() {
        assertNull(sameBoot(3 * 24 * hour))
    }

    @Test
    fun `clock set forward past the alarm is not a miss`() {
        // Real time: 10 minutes after planning; wall clock jumped 3 hours ahead.
        val result = MissedAlarmCheck.evaluate(plan, null, plannedWall + 3 * hour, plannedElapsed + 10 * minute, 12)
        assertNull(result)
    }

    @Test
    fun `clock set back before the alarm is not a miss`() {
        // Real time is well past 07:00, but the wall clock shows 06:30: it will still ring.
        val result = MissedAlarmCheck.evaluate(plan, null, plannedWall + 30 * minute, plannedElapsed + 2 * hour, 12)
        assertNull(result)
    }

    @Test
    fun `time zone change keeps the epoch time and is judged by real time`() {
        // A zone change moves no epoch millis: same as no change at all.
        assertEquals(MissedAlarmReason.NOT_FIRED, sameBoot(hour + 20 * minute))
        assertNull(sameBoot(hour - 20 * minute))
    }

    @Test
    fun `phone off at the alarm time`() {
        // Rebooted at 07:30 (after the alarm), checked at 07:35.
        val now = trigger + 35 * minute
        val result = MissedAlarmCheck.evaluate(plan, null, now, 5 * minute, 13)
        assertEquals(MissedAlarmReason.DEVICE_OFF, result)
    }

    @Test
    fun `rebooted before the alarm and not unlocked in time`() {
        // Nightly restart at 06:30, unlocked only at 08:00: apps start after the first unlock,
        // the alarm could not be set again. Not blamed on the battery manager.
        val now = trigger + hour
        val result = MissedAlarmCheck.evaluate(plan, null, now, 90 * minute, 13)
        assertEquals(MissedAlarmReason.REBOOTED, result)
    }

    private fun pending(sincePlan: Long, lastFired: Long? = null) =
        MissedAlarmCheck.isPending(plan, lastFired, plannedWall + sincePlan, plannedElapsed + sincePlan, 12)

    @Test
    fun `due alarm inside the grace period is pending`() {
        assertTrue(pending(hour + 5 * minute))
    }

    @Test
    fun `alarm not due yet, rung or past the grace period is not pending`() {
        assertFalse(pending(30 * minute))
        assertFalse(pending(hour + 5 * minute, lastFired = trigger))
        assertFalse(pending(hour + 15 * minute))
    }

    @Test
    fun `clock set forward onto the alarm time is not pending`() {
        val result = MissedAlarmCheck.isPending(plan, null, trigger + 5 * minute, plannedElapsed + 10 * minute, 12)
        assertFalse(result)
    }

    @Test
    fun `pending alarm judged later is missed`() {
        assertTrue(pending(hour + 5 * minute))
        assertEquals(MissedAlarmReason.NOT_FIRED, sameBoot(hour + 20 * minute))
    }

    @Test
    fun `elapsed time going backwards means a reboot even without boot count`() {
        val now = trigger + 35 * minute
        val unknownBoot = plan.copy(bootCount = -1)
        val result = MissedAlarmCheck.evaluate(unknownBoot, null, now, 5 * minute, -1)
        assertEquals(MissedAlarmReason.DEVICE_OFF, result)
    }
}
