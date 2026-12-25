// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.data.update

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.model.AppSettings
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WhatsNewTest {
    private val store = object : UpdateStore {
        override val state = MutableStateFlow(UpdateState())
        override suspend fun update(change: (UpdateState) -> UpdateState) = state.updateAndGet(change)
    }
    private val settings = FakeSettings()
    private val whatsNew = WhatsNew(store, settings, emptySet())

    private fun app(version: String, updated: Boolean = true, ran1024: Boolean = true) =
        InstalledApp(version, updated, ran1024)

    private fun introductionDone() {
        settings.data.value = AppSettingsState(firstRunOnboardingDone = true)
    }

    @Test fun `new installation shows nothing, its first update does, once`() = runTest {
        whatsNew.onAppStart(app("1.0.25", updated = false, ran1024 = false))
        assertFalse(whatsNew.due.first())
        introductionDone()
        whatsNew.onAppStart(app("1.0.25", updated = false))
        assertFalse(whatsNew.due.first())

        whatsNew.onAppStart(app("1.0.26"))
        assertTrue(whatsNew.due.first())
        assertEquals("1.0.25", whatsNew.updatedFrom.first().toString())
        whatsNew.markShown()
        whatsNew.onAppStart(app("1.0.26"))
        assertFalse(whatsNew.due.first())
        // Still known for "What's new?" in the settings.
        assertEquals("1.0.25", whatsNew.updatedFrom.first().toString())
    }

    @Test fun `update from versions that recorded nothing`() = runTest {
        introductionDone()
        whatsNew.onAppStart(app("1.0.25", ran1024 = true))
        assertTrue(whatsNew.due.first())
        assertEquals("1.0.24", whatsNew.updatedFrom.first().toString())
    }

    @Test fun `two updates without opening the app count from the first`() = runTest {
        introductionDone()
        whatsNew.onAppStart(app("1.0.25", ran1024 = false))
        whatsNew.onAppStart(app("1.0.26"))
        assertTrue(whatsNew.due.first())
        assertEquals("0.0", whatsNew.updatedFrom.first().toString())
    }

    @Test fun `app data deleted after an update shows nothing`() = runTest {
        whatsNew.onAppStart(app("1.0.25"))
        assertFalse(whatsNew.due.first())
        assertNull(whatsNew.updatedFrom.first())
    }

    @Test fun `waits for every other start dialog`() = runTest {
        assertFalse(whatsNew.otherDialogPending.first())
        val pending = listOf(MutableStateFlow(false), MutableStateFlow(true))
        val dialogs = pending.map { flow -> object : StartupDialog { override val pending = flow } }.toSet()
        val waiting = WhatsNew(store, settings, dialogs)
        assertTrue(waiting.otherDialogPending.first())
        pending[1].value = false
        assertFalse(waiting.otherDialogPending.first())
    }

    @Test fun `recognizes 1_0_24 by the file it left`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val trace = File(context.applicationInfo.dataDir, InstalledApp.TRACE_OF_1_0_24)
        trace.delete()
        assertEquals(false, InstalledApp.read(context)?.ran1024)
        trace.parentFile?.mkdirs()
        trace.writeText("<map/>")
        assertEquals(true, InstalledApp.read(context)?.ran1024)
    }

    /** It runs before the language is read from that file (RadioWaveApp.onCreate). */
    @Test fun `reading the installation leaves the old settings file alone`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences(AppSettings.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(AppSettings.KEY_APP_LANGUAGE, AppSettings.LANGUAGE_DE)
            .commit()
        InstalledApp.read(context)
        assertTrue(File(context.applicationInfo.dataDir, "shared_prefs/${AppSettings.PREFS_NAME}.xml").exists())
    }
}
