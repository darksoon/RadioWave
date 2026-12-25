// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.content.Context
import android.content.Intent
import android.view.KeyEvent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ForegroundObligationTest {

    private fun key(code: Int) = Intent(Intent.ACTION_MEDIA_BUTTON)
        .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, code))

    @Test
    fun `play keys and unknown commands may be foreground starts`() {
        assertTrue(ForegroundObligation.mayBeOwed(key(KeyEvent.KEYCODE_MEDIA_PLAY)))
        assertTrue(ForegroundObligation.mayBeOwed(key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)))
        assertTrue(ForegroundObligation.mayBeOwed(key(KeyEvent.KEYCODE_HEADSETHOOK)))
        assertTrue(ForegroundObligation.mayBeOwed(Intent()))
        assertTrue(ForegroundObligation.mayBeOwed(Intent("some.other.app.ACTION")))
    }

    @Test
    fun `plain starts get no notification of ours`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertFalse(ForegroundObligation.mayBeOwed(null))
        assertFalse(ForegroundObligation.mayBeOwed(PlaybackServiceIntents.appStart(context)))
        assertFalse(ForegroundObligation.mayBeOwed(key(KeyEvent.KEYCODE_MEDIA_PAUSE)))
        assertFalse(ForegroundObligation.mayBeOwed(key(KeyEvent.KEYCODE_MEDIA_STOP)))
        assertFalse(ForegroundObligation.mayBeOwed(Intent(Intent.ACTION_MEDIA_BUTTON)))
        assertFalse(ForegroundObligation.mayBeOwed(Intent("androidx.media3.session.CUSTOM_NOTIFICATION_ACTION")))
        assertFalse(ForegroundObligation.mayBeOwed(Intent().putExtra("androidx.media3.session.intent.uid", "x")))
    }
}
