// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MainActivityLaunchTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** With the default mode every start with another intent put one more instance on the task. */
    @Test fun `there is only one instance, however the app is opened`() {
        val info = context.packageManager.getActivityInfo(ComponentName(context, MainActivity::class.java), 0)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TASK, info.launchMode)
    }

    @Test fun `an intent repeated by the recent apps is no new request`() {
        val voice = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        assertFalse(voice.isFromRecents)
        assertTrue(Intent(voice).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY).isFromRecents)
        assertFalse(null.isFromRecents)
    }
}
