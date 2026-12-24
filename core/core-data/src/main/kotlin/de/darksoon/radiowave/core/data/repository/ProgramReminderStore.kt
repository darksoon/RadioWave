// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.model.ProgramReminder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import javax.inject.Inject
import javax.inject.Singleton

/** Programme reminders, stored only on the device. Planning them is up to the caller. */
interface ProgramReminderStore {
    val reminders: Flow<List<ProgramReminder>>

    /** Something is stored that this version can't read. It is kept, but does not remind. */
    val hasUnreadable: Flow<Boolean>

    /** Removes what [hasUnreadable] is about; only when the user asks for it. */
    suspend fun discardUnreadable()

    /** Replaces the readable reminders in one step; unreadable ones stay stored. */
    suspend fun update(transform: (List<ProgramReminder>) -> List<ProgramReminder>)
}

// Declared before the store that uses it: top-level values are set in this order.
internal val REMINDERS_KEY = stringPreferencesKey("reminders_v1")

// Separate file, like the saved tracks: independent of the settings.
private val Context.programReminderDataStore by preferencesDataStore(
    name = "program_reminders",
    corruptionHandler = BrokenDataStores.markUnreadable("program_reminders", REMINDERS_KEY),
)

@Singleton
class DataStoreProgramReminderStore internal constructor(
    private val dataStore: DataStore<Preferences>,
) : ProgramReminderStore {

    @Inject
    constructor(@ApplicationContext context: Context) : this(context.programReminderDataStore)

    private val key = REMINDERS_KEY

    /** The whole text, if it was no list at all when new reminders had to be written. */
    private val unreadableKey = stringPreferencesKey("reminders_unreadable")
    private val json = Json { ignoreUnknownKeys = true }

    /** The stored text: each entry on its own, so one bad entry does not take the others along. */
    private class Stored(
        val reminders: List<ProgramReminder>,
        val unreadableEntries: List<JsonElement> = emptyList(),
        val isBroken: Boolean = false,
    )

    override val reminders: Flow<List<ProgramReminder>> = dataStore.data
        .map { prefs -> decode(prefs[key]).reminders }
        .catch { error -> emit(emptyList<ProgramReminder>().also { logUnreadable(error) }) }

    override val hasUnreadable: Flow<Boolean> = dataStore.data
        .map { prefs ->
            val stored = decode(prefs[key])
            stored.isBroken || stored.unreadableEntries.isNotEmpty() || prefs[unreadableKey] != null
        }
        .catch { emit(true) }

    override suspend fun update(transform: (List<ProgramReminder>) -> List<ProgramReminder>) {
        dataStore.edit { prefs ->
            val stored = decode(prefs[key])
            val updated = transform(stored.reminders)
            if (updated == stored.reminders) return@edit
            if (stored.isBroken) prefs[unreadableKey] = prefs[key].orEmpty()
            write(prefs, updated, stored.unreadableEntries)
        }
    }

    override suspend fun discardUnreadable() {
        dataStore.edit { prefs ->
            prefs.remove(unreadableKey)
            write(prefs, decode(prefs[key]).reminders, emptyList())
        }
    }

    private fun write(prefs: MutablePreferences, reminders: List<ProgramReminder>, unreadable: List<JsonElement>) {
        val entries = reminders.map { json.encodeToJsonElement(ProgramReminder.serializer(), it) } + unreadable
        if (entries.isEmpty()) prefs.remove(key) else prefs[key] = JsonArray(entries).toString()
    }

    private fun decode(raw: String?): Stored {
        raw ?: return Stored(emptyList())
        val entries = runCatching { json.parseToJsonElement(raw).jsonArray }
            .onFailure(::logUnreadable)
            .getOrElse { return Stored(emptyList(), isBroken = true) }
        val reminders = mutableListOf<ProgramReminder>()
        val unreadable = mutableListOf<JsonElement>()
        for (entry in entries) {
            runCatching { json.decodeFromJsonElement(ProgramReminder.serializer(), entry) }
                .onSuccess { reminders += it }
                .onFailure {
                    logUnreadable(it)
                    unreadable += entry
                }
        }
        return Stored(reminders, unreadable)
    }

    // Only the kind of error: the message may quote the stored text.
    private fun logUnreadable(error: Throwable) {
        Log.w("RadioWaveReminder", "Stored reminders are unreadable (${error.javaClass.simpleName})")
    }
}
