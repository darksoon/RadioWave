// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.player.AlarmScheduler
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Re-registers the radio alarm when AlarmManager forgot it (reboot, app update) or its
 * wall-clock time moved (time or time zone changed), and when the "Alarms & reminders"
 * access was granted. [AlarmScheduler.update] also stores the plan for the missed-alarm
 * check, so after an update from a version without plans (MY_PACKAGE_REPLACED is delivered
 * without the app being opened) the plan exists before the next alarm.
 */
@AndroidEntryPoint
class AlarmRescheduleReceiver : BroadcastReceiver() {
    @Inject
    lateinit var settingsRepository: SettingsRepository

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in HANDLED_ACTIONS) return
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                AlarmScheduler.update(appContext, settingsRepository.data.first())
                // A pending snooze is forgotten on reboot as well.
                AlarmScheduler.restoreSnooze(appContext)
            } catch (e: Exception) {
                // Never crash the process from a system broadcast; the next app start
                // re-registers the alarm anyway (RadioWaveApp).
                android.util.Log.w("RadioWaveAlarm", "Could not re-register the alarm", e)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val HANDLED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
    }
}
