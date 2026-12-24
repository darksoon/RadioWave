// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.update

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.data.repository.BrokenDataStores
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** What this device remembers about app versions. */
data class UpdateState(
    /** Hint the user closed with ✕ ([AvailableUpdate.id]). */
    val dismissedId: String? = null,
    /** Day (since 1970) of the last look for a new version, for sources with a daily limit. */
    val lastLookDay: Long? = null,
    /** Newest version found by that look. */
    val knownVersion: String? = null,
    /** Version of the previous app start. */
    val lastVersion: String? = null,
    /** Version the user came from with the last update; decides what "What's new" lists. */
    val updatedFrom: String? = null,
    /** "What's new" has not been shown yet since that update. */
    val whatsNewDue: Boolean = false,
)

interface UpdateStore {
    val state: Flow<UpdateState>

    /** Changes the state in one step and returns the new one. */
    suspend fun update(change: (UpdateState) -> UpdateState): UpdateState
}

// Own file: belongs to this installation, so it is neither backed up nor moved to a new phone
// (data_extraction_rules.xml, backup_rules.xml).
private val Context.updateDataStore by preferencesDataStore(
    name = "app_updates",
    corruptionHandler = BrokenDataStores.startEmpty("app_updates"),
)

@Singleton
class DataStoreUpdateStore internal constructor(
    private val dataStore: DataStore<Preferences>,
) : UpdateStore {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.updateDataStore)

    override val state: Flow<UpdateState> = dataStore.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { it.toState() }
        .distinctUntilChanged()

    override suspend fun update(change: (UpdateState) -> UpdateState): UpdateState =
        dataStore.edit { preferences -> preferences.put(change(preferences.toState())) }.toState()

    private fun Preferences.toState() = UpdateState(
        dismissedId = this[DISMISSED],
        lastLookDay = this[LOOK_DAY],
        knownVersion = this[KNOWN],
        lastVersion = this[LAST],
        updatedFrom = this[FROM],
        whatsNewDue = this[DUE] ?: false,
    )

    private fun MutablePreferences.put(state: UpdateState) {
        put(DISMISSED, state.dismissedId)
        put(LOOK_DAY, state.lastLookDay)
        put(KNOWN, state.knownVersion)
        put(LAST, state.lastVersion)
        put(FROM, state.updatedFrom)
        put(DUE, state.whatsNewDue)
    }

    private fun <T> MutablePreferences.put(key: Preferences.Key<T>, value: T?) {
        if (value == null) remove(key) else set(key, value)
    }

    private companion object {
        val DISMISSED = stringPreferencesKey("dismissed_id")
        val LOOK_DAY = longPreferencesKey("last_look_day")
        val KNOWN = stringPreferencesKey("known_version")
        val LAST = stringPreferencesKey("last_version")
        val FROM = stringPreferencesKey("updated_from")
        val DUE = booleanPreferencesKey("whats_new_due")
    }
}
