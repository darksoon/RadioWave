// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.data.update

import android.app.Activity
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Closing the hint, the setting, and what is stored for both. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UpdateHintTest {
    @get:Rule val tmp = TemporaryFolder()

    private val source = FakeSource()
    private val settings = FakeSettings()

    private fun TestScope.store() = DataStoreUpdateStore(
        PreferenceDataStoreFactory.create(scope = backgroundScope) { File(tmp.root, "app_updates.preferences_pb") },
    )

    @Test fun `closed for this version, back for the next one`() = runTest {
        val updates = AppUpdates(source, store(), settings)
        val first = AvailableUpdate("1.0.26")
        assertNull(updates.hint.first())
        source.update.value = first
        assertEquals(first, updates.hint.first())

        updates.dismiss(first)
        assertNull(updates.hint.first())
        // Same version, meanwhile downloaded: still closed.
        source.update.value = first.copy(phase = AvailableUpdate.Phase.READY)
        assertNull(updates.hint.first())

        source.update.value = AvailableUpdate("1.0.27")
        assertEquals("1.0.27", updates.hint.first()?.id)
    }

    @Test fun `turned off - no hint and nobody is asked`() = runTest {
        val updates = AppUpdates(source, store(), settings)
        source.update.value = AvailableUpdate("1.0.26")
        settings.data.value = AppSettingsState(updateHints = false)
        updates.refresh()
        assertEquals(0, source.refreshes)
        assertNull(updates.hint.first())

        settings.data.value = AppSettingsState()
        updates.refresh()
        assertEquals(1, source.refreshes)
        assertEquals("1.0.26", updates.hint.first()?.id)
    }

    @Test fun `a failing source stays silent`() = runTest {
        source.error = IOException("no Play Store")
        AppUpdates(source, store(), settings).refresh()
        assertEquals(1, source.refreshes)
    }

    @Test fun `everything survives storing`() = runTest {
        val store = store()
        assertEquals(UpdateState(), store.state.first())
        val full = UpdateState("a", 20_000L, "1.0.26", "1.0.25", "1.0.24", true)
        assertEquals(full, store.update { full })
        assertEquals(full, store.state.first())
        assertEquals(UpdateState(), store.update { UpdateState() })
    }
}

internal class FakeSource : UpdateSource {
    override val update = MutableStateFlow<AvailableUpdate?>(null)
    var refreshes = 0
    var error: Exception? = null

    override suspend fun refresh() {
        refreshes++
        error?.let { throw it }
    }

    override suspend fun start(activity: Activity) = Unit
}

internal class FakeSettings : SettingsRepository(ApplicationProvider.getApplicationContext()) {
    override val data = MutableStateFlow(AppSettingsState())
}
