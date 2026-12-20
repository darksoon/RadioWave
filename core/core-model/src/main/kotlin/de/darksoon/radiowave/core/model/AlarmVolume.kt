// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import kotlin.math.roundToInt

/**
 * Media volume of the radio alarm, as pure rules (the Android side only reads and writes
 * STREAM_MUSIC and stores [Saved]).
 *
 * The alarm sets the media volume to its own level and remembers what it replaced. "Off"
 * puts the old volume back, but only while the volume is still the one the alarm set: a
 * volume the user changed in the meantime is theirs and stays.
 */
object AlarmVolume {
    /** [previous] = the user's volume before the alarm, [applied] = what the alarm set. */
    data class Saved(val previous: Int, val applied: Int)

    /** Stream index for [percent] of [maxVolume]; never 0 (silent) when the stream has steps. */
    fun target(maxVolume: Int, percent: Int): Int {
        if (maxVolume <= 0) return 0
        val wanted = (maxVolume * AlarmSchedule.sanitizeVolumePercent(percent) / 100f).roundToInt()
        return wanted.coerceIn(1, maxVolume)
    }

    /**
     * The alarm fires with the media volume at [current]. Returns what to set (its [Saved.applied])
     * and to remember. [pending] is the record of an earlier alarm that wasn't switched off
     * (snooze): while its volume is untouched, the user's volume from before stays the one to
     * restore, not the alarm's own.
     */
    fun apply(current: Int, maxVolume: Int, percent: Int, pending: Saved?): Saved {
        val previous = if (pending != null && current == pending.applied) pending.previous else current
        return Saved(previous = previous, applied = target(maxVolume, percent))
    }

    /** Volume to restore on "Off", or null to leave the current volume alone. */
    fun restoreTo(current: Int, saved: Saved?): Int? {
        if (saved == null) return null
        if (current != saved.applied) return null // the user changed it meanwhile
        return saved.previous.takeIf { it != current }
    }
}
