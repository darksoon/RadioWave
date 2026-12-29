// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.data.repository

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import de.darksoon.radiowave.core.model.ProgramReminder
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BrokenDataStoresTest {
    @get:Rule val tmp = TemporaryFolder()

    private val garbage = byteArrayOf(-1, -1, -1, -1, 7, 0, 3)

    private fun TestScope.damagedStore(handler: ReplaceFileCorruptionHandler<Preferences>) =
        PreferenceDataStoreFactory.create(corruptionHandler = handler, scope = backgroundScope) {
            File(tmp.root, "damaged.preferences_pb").also { it.writeBytes(garbage) }
        }

    @Test fun `damaged settings start over`() = runTest {
        val store = damagedStore(BrokenDataStores.startEmpty("test"))
        assertTrue(store.data.first().asMap().isEmpty())
    }

    @Test fun `damaged reminders are reported and can be discarded`() = runTest {
        val store = DataStoreProgramReminderStore(
            damagedStore(BrokenDataStores.markUnreadable("test", REMINDERS_KEY)),
        )
        assertEquals(emptyList<ProgramReminder>(), store.reminders.first())
        assertTrue(store.hasUnreadable.first())

        store.discardUnreadable()
        assertFalse(store.hasUnreadable.first())
    }

    // How the app treats such a text (says so, can be cleared): SavedTracksRepositoryTest.
    @Test fun `damaged saved songs do not turn into an empty list`() = runTest {
        val store = damagedStore(BrokenDataStores.markUnreadable("test", SavedTracksRepository.KEY))
        assertEquals(BrokenDataStores.UNREADABLE, store.data.first()[SavedTracksRepository.KEY])
    }
}
