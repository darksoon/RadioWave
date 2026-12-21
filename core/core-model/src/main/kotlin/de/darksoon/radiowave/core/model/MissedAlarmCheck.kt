// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

/**
 * The radio alarm as it was last planned, stored next to the AlarmManager registration so a
 * later check can tell whether it rang.
 *
 * @property triggerAtMs planned ring time (epoch millis, wall clock).
 * @property plannedAtWallMs wall-clock time when it was planned.
 * @property plannedAtElapsedMs elapsedRealtime when it was planned (monotonic, stops at reboot).
 * @property bootCount Settings.Global.BOOT_COUNT when it was planned, or -1 if unknown.
 * @property registered false when the alarm could not be registered at all (no
 *   "Alarms & reminders" access): it was wanted but could never ring.
 */
data class PlannedAlarm(
    val triggerAtMs: Long,
    val plannedAtWallMs: Long,
    val plannedAtElapsedMs: Long,
    val bootCount: Int,
    val registered: Boolean = true,
)

/** Why a planned alarm did not ring. */
enum class MissedAlarmReason {
    /** Registered, the phone was on, but it never fired (app killed, battery optimization). */
    NOT_FIRED,

    /** "Alarms & reminders" access was missing, nothing could be registered. */
    NOT_ALLOWED,

    /** The phone was off or restarting at the alarm time. */
    DEVICE_OFF,

    /**
     * The phone restarted before the alarm time (e.g. a nightly update) and was not unlocked
     * until after it: Android starts apps only after the first unlock, so the alarm could not
     * be set again in time. Not the battery manager's fault.
     */
    REBOOTED,
}

/**
 * Pure rules for "the radio alarm did not ring". Evaluated whenever the alarm is planned again
 * (app start, boot, clock or time zone change, settings change), before the old plan is
 * overwritten.
 */
object MissedAlarmCheck {
    /**
     * An alarm counts as missed only this long after its time. Covers a slow cold start (the
     * alarm itself may start the process and plan the next one before the ring is recorded).
     */
    const val GRACE_MS = 10 * 60_000L

    /** A ring this much before the planned time still counts (rounding, early delivery). */
    const val EARLY_TOLERANCE_MS = 60_000L

    /** A ring up to this long after the planned time still belongs to that alarm. */
    const val LATE_RING_MS = 60 * 60_000L

    /** A missed alarm older than this is not reported any more (stale plan). */
    const val MAX_AGE_MS = 24 * 60 * 60_000L

    /**
     * Returns why [plan] did not ring, or null when it rang, is not due yet or the check can't
     * tell. [lastFiredAtMs] is the wall-clock time of the last ring (any regular alarm).
     *
     * Clock changes: within the same boot, the real time since planning is known from
     * elapsedRealtime. An alarm that is overdue only on the wall clock (clock set forward)
     * is not a miss; AlarmManager either rings it at once or it is re-planned. One that is
     * overdue in real time but not on the wall clock (clock set back) will still ring.
     */
    fun evaluate(
        plan: PlannedAlarm?,
        lastFiredAtMs: Long?,
        nowWallMs: Long,
        nowElapsedMs: Long,
        bootCount: Int,
    ): MissedAlarmReason? {
        if (plan == null) return null
        val trigger = plan.triggerAtMs
        if (rang(trigger, lastFiredAtMs)) return null
        if (nowWallMs < trigger + GRACE_MS) return null
        if (nowWallMs - trigger > MAX_AGE_MS) return null

        val sameBoot = nowElapsedMs >= plan.plannedAtElapsedMs &&
            (bootCount < 0 || plan.bootCount < 0 || bootCount == plan.bootCount)
        if (sameBoot) {
            val realNow = plan.plannedAtWallMs + (nowElapsedMs - plan.plannedAtElapsedMs)
            // Overdue only because the clock was set forward.
            if (realNow < trigger + GRACE_MS) return null
            return if (plan.registered) MissedAlarmReason.NOT_FIRED else MissedAlarmReason.NOT_ALLOWED
        }
        // Rebooted since planning: elapsed times don't compare. Booted after the alarm
        // time means the phone was off (or restarting) when it should have rung.
        // Booted before it: the alarm was not set again in time, which happens when the phone
        // restarted at night and was only unlocked later (apps start after the first unlock).
        val bootWallMs = nowWallMs - nowElapsedMs
        return when {
            bootWallMs > trigger -> MissedAlarmReason.DEVICE_OFF
            !plan.registered -> MissedAlarmReason.NOT_ALLOWED
            else -> MissedAlarmReason.REBOOTED
        }
    }

    /**
     * True while [plan] is due but still inside [GRACE_MS] and has not rung: it can't be
     * judged yet, so it must be kept (as pending) instead of being replaced by the next plan.
     * Only for real due-ness: an alarm overdue just because the clock was set forward is not
     * pending.
     */
    fun isPending(
        plan: PlannedAlarm?,
        lastFiredAtMs: Long?,
        nowWallMs: Long,
        nowElapsedMs: Long,
        bootCount: Int,
    ): Boolean {
        if (plan == null) return false
        val trigger = plan.triggerAtMs
        if (rang(trigger, lastFiredAtMs)) return false
        if (nowWallMs < trigger || nowWallMs >= trigger + GRACE_MS) return false
        val sameBoot = nowElapsedMs >= plan.plannedAtElapsedMs &&
            (bootCount < 0 || plan.bootCount < 0 || bootCount == plan.bootCount)
        if (!sameBoot) return true
        val realNow = plan.plannedAtWallMs + (nowElapsedMs - plan.plannedAtElapsedMs)
        return realNow >= trigger
    }

    /** [lastFiredAtMs] is a ring of the alarm at [trigger] (not of an earlier or later one). */
    fun rang(trigger: Long, lastFiredAtMs: Long?): Boolean =
        lastFiredAtMs != null && lastFiredAtMs in (trigger - EARLY_TOLERANCE_MS)..(trigger + LATE_RING_MS)
}
