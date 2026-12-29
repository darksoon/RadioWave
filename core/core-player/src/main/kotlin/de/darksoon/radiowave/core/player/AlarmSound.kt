// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.os.Build
import androidx.annotation.VisibleForTesting

/**
 * The radio alarm's station as an alarm sound (USAGE_ALARM, alarm volume).
 *
 * Android 17 refuses media sound, audio focus and volume changes to an app that starts in the
 * background without the user doing something, and an alarm in the morning is just that. Alarm
 * sounds of an app with the "Alarms & reminders" access are exempt
 * (developer.android.com/about/versions/17/changes/bg-audio).
 *
 * Only there: on older versions the alarm works as a media sound, and an alarm sound behaves
 * differently (it also plays on the speaker with headphones connected and has its own volume).
 */
object AlarmSound {
    private const val FIRST_SDK = 37

    @VisibleForTesting
    var neededForTest: Boolean? = null

    val isNeeded: Boolean get() = neededForTest ?: (Build.VERSION.SDK_INT >= FIRST_SDK)

    /** The radio player plays as an alarm sound now (set by the player only). */
    @Volatile
    var inUse: Boolean = false
        internal set

    /**
     * The alarm is over but its station still plays at the alarm volume: the user's alarm
     * volume comes back once the player has left the alarm sound ([AlarmVolumeStore.restore]).
     */
    @Volatile
    internal var restoreVolumeAfterwards: Boolean = false
}
