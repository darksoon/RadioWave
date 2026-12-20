// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.settings

import android.content.Context
import de.darksoon.radiowave.core.player.AlarmScheduler

/**
 * The alarm switch in the settings. Switching it off also ends a pending snooze, its
 * "Snoozing until …" notification and gives the media volume back (unless changed meanwhile);
 * the regular alarm follows the stored setting (RadioWaveApp).
 */
internal suspend fun switchAlarm(context: Context, enabled: Boolean, store: suspend (Boolean) -> Unit) {
    if (!enabled) AlarmScheduler.cancelSnooze(context)
    store(enabled)
}
