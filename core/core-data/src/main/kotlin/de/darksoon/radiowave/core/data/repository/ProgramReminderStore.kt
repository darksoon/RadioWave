// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.model.ProgramReminder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** Programme reminders, stored only on the device. Planning them is up to the caller. */
interface ProgramReminderStore {
    val reminders: Flow<List<ProgramReminder>>

    /** Replaces the list in one step. */
    suspend fun update(transform: (List<ProgramReminder>) -> List<ProgramReminder>)
}

// Separate file, like the saved tracks: independent of the settings.
private val Context.programReminderDataStore by preferencesDataStore(name = "program_reminders")

@Singleton
class DataStoreProgramReminderStore internal constructor(
    private val dataStore: DataStore<Preferences>,
) : ProgramReminderStore {

    @Inject
    constructor(@ApplicationContext context: Context) : this(context.programReminderDataStore)

    private val key = stringPreferencesKey("reminders_v1")
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(ProgramReminder.serializer())

    override val reminders: Flow<List<ProgramReminder>> = dataStore.data.map { prefs -> decode(prefs[key]) }

    override suspend fun update(transform: (List<ProgramReminder>) -> List<ProgramReminder>) {
        dataStore.edit { prefs ->
            val current = decode(prefs[key])
            val updated = transform(current)
            when {
                updated.isEmpty() -> prefs.remove(key)
                updated != current -> prefs[key] = json.encodeToString(serializer, updated)
            }
        }
    }

    private fun decode(raw: String?): List<ProgramReminder> {
        raw ?: return emptyList()
        return runCatching { json.decodeFromString(serializer, raw) }
            .onFailure { Log.w("RadioWaveReminder", "Stored reminders are unreadable", it) }
            .getOrDefault(emptyList())
    }
}
