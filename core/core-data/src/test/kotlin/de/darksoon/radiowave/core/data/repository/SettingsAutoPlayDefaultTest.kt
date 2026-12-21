// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.data.repository

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Autoplay on Android Auto connect is off unless the user turned it on (Auto quality rule MA-1).
 * The key is only ever written by the settings switch, so an explicit "on" survives.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsAutoPlayDefaultTest {

    private val repository = SettingsRepository(ApplicationProvider.getApplicationContext())

    @Test fun `autoplay on Android Auto connect is off when never set`() = runTest {
        assertFalse(repository.data.first().autoPlayOnAndroidAutoConnect)
        assertFalse(AppSettingsState().autoPlayOnAndroidAutoConnect)
    }

    @Test fun `autoplay the user turned on stays on`() = runTest {
        repository.setAutoPlayOnAndroidAutoConnect(true)
        assertTrue(repository.data.first().autoPlayOnAndroidAutoConnect)
        repository.setAutoPlayOnAndroidAutoConnect(false)
        assertFalse(repository.data.first().autoPlayOnAndroidAutoConnect)
    }
}
