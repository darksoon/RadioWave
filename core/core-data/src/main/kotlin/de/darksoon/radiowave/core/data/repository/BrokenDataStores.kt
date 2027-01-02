// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import kotlin.random.Random

/**
 * What to do when a settings file itself is damaged (e.g. after a power loss). Without a
 * handler every read throws, which for the settings meant a crash at every app start.
 */
internal object BrokenDataStores {
    /** Start over with the default values. */
    fun startEmpty(name: String): ReplaceFileCorruptionHandler<Preferences> = ReplaceFileCorruptionHandler {
        Log.w("RadioWave", "Damaged file replaced: $name")
        emptyPreferences()
    }

    /**
     * For lists the user made: not simply an empty list. [key] gets a text that is no JSON, so
     * the store's own handling of unreadable lists applies: it says so, and the user decides
     * about starting over.
     */
    fun markUnreadable(name: String, key: Preferences.Key<String>): ReplaceFileCorruptionHandler<Preferences> =
        ReplaceFileCorruptionHandler {
            Log.w("RadioWave", "Damaged file marked as unreadable: $name")
            preferencesOf(key to UNREADABLE)
        }

    /** Gone together with the rest of the file when one of the above replaced it. */
    suspend fun mark(store: DataStore<Preferences>): Int =
        store.edit { if (it[MARK] == null) it[MARK] = Random.nextInt(1, Int.MAX_VALUE) }[MARK]!!

    internal const val UNREADABLE = "damaged file"
    private val MARK = intPreferencesKey("sync_mark")
}
