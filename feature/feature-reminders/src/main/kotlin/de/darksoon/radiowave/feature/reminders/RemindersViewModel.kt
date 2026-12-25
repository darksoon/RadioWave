// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.reminders

import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.model.ProgramReminder
import de.darksoon.radiowave.core.player.AlarmScheduler
import de.darksoon.radiowave.core.player.reminder.ProgramReminders
import de.darksoon.radiowave.core.player.reminder.ReminderNotices
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class RemindersViewModel @Inject constructor(
    private val programReminders: ProgramReminders,
    @param:ApplicationContext private val context: Context,
) : ViewModel() {

    /** Null until the stored list was read. */
    val reminders: StateFlow<List<ProgramReminder>?> = programReminders.reminders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Stored reminders this version can't read. */
    val hasUnreadable: StateFlow<Boolean> = programReminders.hasUnreadable
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun discardUnreadable() = finishing { programReminders.discardUnreadable() }

    // Stored and planned completely even if the screen closes right after the tap.
    fun save(reminder: ProgramReminder) = finishing { programReminders.save(reminder) }

    fun setEnabled(id: String, enabled: Boolean) = finishing { programReminders.setEnabled(id, enabled) }

    fun delete(id: String) = finishing { programReminders.delete(id) }

    private fun finishing(block: suspend () -> Unit) {
        viewModelScope.launch {
            withContext(NonCancellable) {
                // Storage full or unreadable: say so instead of crashing.
                runCatching { block() }.onFailure { error ->
                    Log.w("RadioWaveReminder", "Could not change the reminders", error)
                    Toast.makeText(context, R.string.reminders_change_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun canNotify(): Boolean = ReminderNotices.canShow(context)

    fun hasNotificationPermission(): Boolean = ReminderNotices.hasPermission(context)

    fun notificationSettingsIntent(): Intent = ReminderNotices.settingsIntent(context)

    /** Exact alarms are allowed (given for the radio alarm); reminders also work without. */
    fun isOnTime(): Boolean = AlarmScheduler.canScheduleExact(context)

    fun exactAlarmSettingsIntent(): Intent? = AlarmScheduler.exactAlarmSettingsIntent(context)
}
