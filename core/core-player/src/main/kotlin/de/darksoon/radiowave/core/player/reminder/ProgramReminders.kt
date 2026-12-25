// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.reminder

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.data.policy.StationDirectoryBlocklist
import de.darksoon.radiowave.core.data.repository.ProgramReminderStore
import de.darksoon.radiowave.core.model.ProgramReminder
import de.darksoon.radiowave.core.model.ProgramReminderPlanner
import java.time.ZonedDateTime
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Programme reminders: every change is stored and planned in one go, and [sync] brings
 * notifications and alarms in line with the stored list. Rules: [ProgramReminderPlanner].
 */
@Singleton
class ProgramReminders @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val store: ProgramReminderStore,
) {
    private val mutex = Mutex()

    /** Replaceable in tests. */
    internal var now: () -> ZonedDateTime = { ZonedDateTime.now() }

    val reminders: Flow<List<ProgramReminder>> = store.reminders

    /** Stored reminders this version can't read; kept until [discardUnreadable]. */
    val hasUnreadable: Flow<Boolean> = store.hasUnreadable

    suspend fun discardUnreadable() = mutex.withLock { store.discardUnreadable() }

    /** Adds [reminder] or replaces the one with its id, switched on for its next occurrence. */
    suspend fun save(reminder: ProgramReminder): ProgramReminder = mutex.withLock {
        val armed = ProgramReminderPlanner.arm(reminder.copy(title = reminder.title.trim()), now())
        store.update { list ->
            if (list.any { it.id == armed.id }) list.map { if (it.id == armed.id) armed else it } else list + armed
        }
        syncLocked()
        armed
    }

    /** Changes the whole list in one step (restoring a backup) and plans it. */
    suspend fun edit(transform: (List<ProgramReminder>) -> List<ProgramReminder>) = mutex.withLock {
        store.update(transform)
        syncLocked()
    }

    suspend fun setEnabled(id: String, enabled: Boolean) = mutex.withLock {
        val now = now()
        store.update { list ->
            list.map {
                when {
                    it.id != id || it.enabled == enabled -> it
                    enabled -> ProgramReminderPlanner.arm(it, now)
                    else -> ProgramReminderPlanner.disarm(it)
                }
            }
        }
        syncLocked()
    }

    suspend fun delete(id: String) = mutex.withLock {
        store.update { list -> list.filterNot { it.id == id } }
        ReminderNotices.dismiss(context, id)
        syncLocked()
    }

    /**
     * Shows what is due and registers the next alarm. Safe to call any time: an alarm that
     * fired, app start, reboot, clock change.
     */
    suspend fun sync() = mutex.withLock { syncLocked() }

    private suspend fun syncLocked() {
        // The stored station copies bypass the directory: the content policy applies here too.
        val (blocked, allowed) = store.reminders.first().partition { StationDirectoryBlocklist.isBlocked(it.toStation()) }
        val blockedIds = blocked.map { it.id }
        val plan = ProgramReminderPlanner.evaluate(allowed, now())
        // Shown before it is ticked off: a crash in between repeats a reminder, never loses one.
        val notShown = plan.due.filterNot { ReminderNotices.show(context, it) }.associateBy { it.id }
        val planned = plan.reminders.map { reminder ->
            val due = notShown[reminder.id]
            if (due == null || reminder.isRepeating) reminder else ProgramReminderPlanner.missed(reminder, due.plannedAtMs)
        }.associateBy { it.id }
        // Changes what was read, never replaces the list: a failed read looks like an empty one
        // and must not delete everything.
        store.update { stored -> stored.filterNot { it.id in blockedIds }.map { planned[it.id] ?: it } }
        ReminderAlarms.register(context, plan.nextAtMs)
    }

    companion object {
        fun newId(): String = UUID.randomUUID().toString()
    }
}
