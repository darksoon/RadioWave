// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PlaybackServiceIntentsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun widgetIntentsCarryAValidToken() {
        val play = PlaybackServiceIntents.playFavorite(context, "uuid-1")
        val resume = PlaybackServiceIntents.resume(context)
        assertTrue(PlaybackServiceIntents.isTrusted(context, play))
        assertTrue(PlaybackServiceIntents.isTrusted(context, resume))
        assertEquals(
            play.getStringExtra(PlaybackServiceIntents.EXTRA_TOKEN),
            resume.getStringExtra(PlaybackServiceIntents.EXTRA_TOKEN),
        )
    }

    @Test
    fun foreignIntentsAreRejected() {
        val bare = Intent(PlaybackServiceIntents.ACTION_RESUME)
            .setComponent(PlaybackServiceIntents.serviceComponent(context))
        val forged = Intent(bare).putExtra(PlaybackServiceIntents.EXTRA_TOKEN, "00")
        assertFalse(PlaybackServiceIntents.isTrusted(context, bare))
        assertFalse(PlaybackServiceIntents.isTrusted(context, forged))
    }

    @Test
    fun onlyTheAppsSideTasksAreNoSwipe() {
        // Tile/shortcut: the trampoline's own task ends right after it started playback.
        val trampolineTask = Intent("de.darksoon.radiowave.action.SHORTCUT_RESUME")
            .setClassName(context.packageName, "de.darksoon.radiowave.PlaybackTrampolineActivity")
        assertTrue(PlaybackServiceIntents.isSideTask(trampolineTask))
        // Full-screen alarm left for another app: the station it woke with plays on.
        val alarmTask = Intent().setClassName(context.packageName, "de.darksoon.radiowave.AlarmRingingActivity")
        assertTrue(PlaybackServiceIntents.isSideTask(alarmTask))
        // The real app task swiped away from recents still stops playback.
        val appTask = Intent(Intent.ACTION_MAIN).setClassName(context.packageName, "de.darksoon.radiowave.MainActivity")
        assertFalse(PlaybackServiceIntents.isSideTask(appTask))
        assertFalse(PlaybackServiceIntents.isSideTask(null))
    }
}
