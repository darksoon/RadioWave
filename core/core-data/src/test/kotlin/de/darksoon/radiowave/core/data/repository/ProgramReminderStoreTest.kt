// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.data.repository

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import de.darksoon.radiowave.core.model.ProgramReminder
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProgramReminderStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private val reminder = ProgramReminder(
        id = "a",
        title = "Show „ü“",
        hour = 20,
        minute = 5,
        days = 0b0010000,
        plannedAtMs = 42L,
        stationUuid = "s",
        stationName = "1LIVE",
        streamUrl = "https://example.test/s",
        countryCode = "DE",
    )

    private fun TestScope.dataStore() = PreferenceDataStoreFactory.create(scope = backgroundScope) {
        File(tmp.root, "reminders.preferences_pb")
    }

    @Test fun `stores, changes and removes reminders`() = runTest {
        val store = DataStoreProgramReminderStore(dataStore())
        assertTrue(store.reminders.first().isEmpty())

        store.update { it + reminder + reminder.copy(id = "b", days = 0, onceDate = "2026-12-25") }
        assertEquals(listOf("a", "b"), store.reminders.first().map { it.id })
        assertEquals(reminder, store.reminders.first().first())

        store.update { list -> list.map { if (it.id == "a") it.copy(enabled = false) else it } }
        assertEquals(listOf(false, true), store.reminders.first().map { it.enabled })

        store.update { emptyList() }
        assertTrue(store.reminders.first().isEmpty())
    }

    @Test fun `unreadable data does not crash`() = runTest {
        val dataStore = dataStore()
        dataStore.edit { it[stringPreferencesKey("reminders_v1")] = "{broken" }
        val store = DataStoreProgramReminderStore(dataStore)
        assertTrue(store.reminders.first().isEmpty())
        store.update { it + reminder }
        assertEquals(listOf(reminder), store.reminders.first())
    }
}
