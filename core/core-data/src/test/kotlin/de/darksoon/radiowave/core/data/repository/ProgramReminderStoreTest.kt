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
import org.junit.Assert.assertFalse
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

        store.update { it + reminder + reminder.copy(id = "b", days = 0, plannedDate = "2026-12-25") }
        assertEquals(listOf("a", "b"), store.reminders.first().map { it.id })
        assertEquals(reminder, store.reminders.first().first())

        store.update { list -> list.map { if (it.id == "a") it.copy(enabled = false) else it } }
        assertEquals(listOf(false, true), store.reminders.first().map { it.enabled })

        store.update { emptyList() }
        assertTrue(store.reminders.first().isEmpty())
    }

    private val key = stringPreferencesKey("reminders_v1")
    private val raw = """{"id":"future","hour":"noon"}"""

    @Test fun `a broken list is kept until the user discards it`() = runTest {
        val dataStore = dataStore()
        dataStore.edit { it[key] = "{broken" }
        val store = DataStoreProgramReminderStore(dataStore)
        assertTrue(store.reminders.first().isEmpty())
        assertTrue(store.hasUnreadable.first())

        // What every app start does.
        store.update { it }
        store.update { emptyList() }
        assertEquals("{broken", dataStore.data.first()[key])

        // New reminders work; the old text moves aside.
        store.update { it + reminder }
        assertEquals(listOf(reminder), store.reminders.first())
        assertTrue(store.hasUnreadable.first())
        assertTrue(dataStore.data.first().asMap().values.contains("{broken"))

        store.discardUnreadable()
        assertFalse(store.hasUnreadable.first())
        assertEquals(listOf(reminder), store.reminders.first())
        assertFalse(dataStore.data.first().asMap().values.contains("{broken"))
    }

    @Test fun `one unreadable entry neither hides nor loses the others`() = runTest {
        val dataStore = dataStore()
        val store = DataStoreProgramReminderStore(dataStore)
        store.update { it + reminder }
        assertFalse(store.hasUnreadable.first())
        dataStore.edit { it[key] = it[key]!!.dropLast(1) + "," + raw + "]" }

        assertEquals(listOf(reminder), store.reminders.first())
        assertTrue(store.hasUnreadable.first())
        store.update { emptyList() }
        assertEquals("[$raw]", dataStore.data.first()[key])

        store.discardUnreadable()
        assertFalse(store.hasUnreadable.first())
        assertTrue(dataStore.data.first().asMap().isEmpty())
    }
}
