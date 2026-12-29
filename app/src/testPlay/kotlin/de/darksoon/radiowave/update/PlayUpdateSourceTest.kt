// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.update

import android.app.Activity
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.google.android.play.core.appupdate.testing.FakeAppUpdateManager
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import de.darksoon.radiowave.core.data.update.AvailableUpdate
import de.darksoon.radiowave.core.data.update.AvailableUpdate.Phase
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** With Google's test double of the Play Store. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayUpdateSourceTest {
    private val play = FakeAppUpdateManager(ApplicationProvider.getApplicationContext())
    private val source = PlayUpdateSource("de.darksoon.radiowave") { play }
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun storePage() = shadowOf(activity).nextStartedActivity?.dataString

    @Test fun `no update, no hint`() = runTest {
        play.setUpdateNotAvailable()
        source.refresh()
        assertNull(source.update.value)
    }

    @Test fun `looking for an update starts nothing`() = runTest {
        play.setUpdateAvailable(42)
        source.refresh()
        assertEquals(AvailableUpdate("42", Phase.AVAILABLE), source.update.value)
        assertFalse(play.isConfirmationDialogVisible)
        assertNull(storePage())
    }

    @Test fun `loads in the background and installs only after a second tap`() = runTest {
        play.setUpdateAvailable(42)
        source.refresh()
        source.start(activity)
        assertTrue(play.isConfirmationDialogVisible)
        assertFalse(play.isImmediateFlowVisible)
        play.userAcceptsUpdate()
        play.downloadStarts()
        assertEquals(Phase.LOADING, source.update.value?.phase)
        play.downloadCompletes()
        assertEquals(Phase.READY, source.update.value?.phase)
        assertFalse(play.isInstallSplashScreenVisible)
        source.start(activity)
        assertTrue(play.isInstallSplashScreenVisible)
    }

    @Test fun `a failed download can be started again`() = runTest {
        play.setUpdateAvailable(42)
        source.refresh()
        source.start(activity)
        play.userAcceptsUpdate()
        play.downloadStarts()
        play.downloadFails()
        assertEquals(Phase.AVAILABLE, source.update.value?.phase)
    }

    @Test fun `opens the store page when Play offers nothing any more`() = runTest {
        play.setUpdateAvailable(42)
        source.refresh()
        play.setUpdateNotAvailable()
        source.start(activity)
        assertEquals("market://details?id=de.darksoon.radiowave", storePage())
    }

    @Test fun `states of the Play Store`() {
        fun phase(availability: Int, status: Int) = PlayUpdateSource.updateOf(42, availability, status)?.phase
        assertNull(phase(UpdateAvailability.UPDATE_NOT_AVAILABLE, InstallStatus.UNKNOWN))
        assertNull(phase(UpdateAvailability.UNKNOWN, InstallStatus.UNKNOWN))
        assertEquals(Phase.AVAILABLE, phase(UpdateAvailability.UPDATE_AVAILABLE, InstallStatus.CANCELED))
        val running = UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS
        assertEquals(Phase.LOADING, phase(running, InstallStatus.PENDING))
        assertEquals(Phase.LOADING, phase(running, InstallStatus.DOWNLOADING))
        assertEquals(Phase.READY, phase(running, InstallStatus.DOWNLOADED))
        assertEquals(Phase.AVAILABLE, phase(running, InstallStatus.FAILED))
    }
}
