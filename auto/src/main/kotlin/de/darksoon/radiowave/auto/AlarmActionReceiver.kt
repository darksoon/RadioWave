// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import de.darksoon.radiowave.core.player.AlarmScheduler

/**
 * "Off" in the "Snoozing until …" notification. A receiver rather than the alarm service:
 * nothing runs while snoozing, and a receiver may always be started from a notification.
 */
class AlarmActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_CANCEL_SNOOZE) return
        AlarmScheduler.cancelSnooze(context)
        AlarmVolumeStore.restore(context)
        AlarmToneService.clearSnoozeNotice(context)
    }

    companion object {
        const val ACTION_CANCEL_SNOOZE = "de.darksoon.radiowave.alarm.CANCEL_SNOOZE"
    }
}
