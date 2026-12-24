// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.search

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.data.repository.BrokenDataStores
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

// Own file: excluded from cloud backups (data_extraction_rules.xml, backup_rules.xml).
private val Context.recentSearchStore by preferencesDataStore(
    name = "recent_searches",
    corruptionHandler = BrokenDataStores.startEmpty("recent_searches"),
)

/** The last search terms, newest first. They stay on this device. */
@Singleton
class RecentSearchStore @Inject constructor(
    @param:ApplicationContext private val context: Context,
) {
    private val key = stringPreferencesKey("terms")

    val terms: Flow<List<String>> = context.recentSearchStore.data.map { decode(it[key]) }

    suspend fun add(term: String) = update { withTerm(it, term) }

    suspend fun remove(term: String) = update { it - term }

    suspend fun clear() = update { emptyList() }

    private suspend fun update(change: (List<String>) -> List<String>) {
        context.recentSearchStore.edit { it[key] = change(decode(it[key])).joinToString("\n") }
    }

    private fun decode(stored: String?): List<String> = stored.orEmpty().split('\n').filter { it.isNotBlank() }

    companion object {
        const val MAX_TERMS = 8
        private const val MIN_LENGTH = 2
        private val WHITESPACE = Regex("\\s+")

        /** [term] first, without its older copy in another case; too short ones are not kept. */
        internal fun withTerm(terms: List<String>, term: String): List<String> {
            val cleaned = term.trim().replace(WHITESPACE, " ")
            if (cleaned.length < MIN_LENGTH) return terms
            return (listOf(cleaned) + terms.filterNot { it.equals(cleaned, ignoreCase = true) }).take(MAX_TERMS)
        }
    }
}
