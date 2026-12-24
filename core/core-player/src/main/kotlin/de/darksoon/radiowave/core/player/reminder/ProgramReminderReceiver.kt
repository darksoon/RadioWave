// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.reminder

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * A programme reminder is due, or the system forgot or moved the alarms (reboot, app update,
 * clock or time zone changed, exact alarms allowed). All of it is one [ProgramReminders.sync].
 * Separate from the radio alarm's receiver, so neither can hold up the other.
 */
class ProgramReminderReceiver : BroadcastReceiver() {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ReminderEntryPoint {
        fun programReminders(): ProgramReminders
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED_ACTIONS) return
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                EntryPointAccessors.fromApplication(appContext, ReminderEntryPoint::class.java)
                    .programReminders()
                    .sync()
            } catch (e: Exception) {
                // Never crash the process from a broadcast; the next app start plans again.
                Log.w("RadioWaveReminder", "Could not update the reminders", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_DUE = "de.darksoon.radiowave.action.PROGRAM_REMINDER_DUE"

        internal val HANDLED_ACTIONS = setOf(
            ACTION_DUE,
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
    }
}
