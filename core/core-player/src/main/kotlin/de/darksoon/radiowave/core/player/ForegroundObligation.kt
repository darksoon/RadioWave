// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.app.Service
import android.content.Intent
import android.os.Build
import android.view.KeyEvent
import androidx.core.content.IntentCompat

/**
 * Which start commands of a media service may come from `startForegroundService()`. Android
 * then insists on `startForeground()` within seconds and kills the app otherwise, whether or not
 * anything ends up playing. Media3 only calls it when the player runs, so the service itself has
 * to answer these commands.
 */
object ForegroundObligation {
    // Private in Media3 (MediaNotificationManager, CustomCommandPendingIntentBuilder).
    private const val MEDIA3_SELF_START_EXTRA = "androidx.media3.session.intent.uid"
    private const val MEDIA3_CUSTOM_ACTION = "androidx.media3.session.CUSTOM_NOTIFICATION_ACTION"

    fun mayBeOwed(intent: Intent?): Boolean = when {
        // Restarted by Android on its own.
        intent == null -> false
        // Play in the notification (up to Android 12) and on headsets is a foreground start,
        // the other keys are plain ones.
        intent.action == Intent.ACTION_MEDIA_BUTTON -> isPlayKey(intent)
        intent.action == MEDIA3_CUSTOM_ACTION -> false
        intent.action == PlaybackServiceIntents.ACTION_APP_START -> false
        // Media3 calls startForeground() right after this start.
        intent.hasExtra(MEDIA3_SELF_START_EXTRA) -> false
        // Unknown command, e.g. from another app: the radio service is exported.
        else -> true
    }

    /** The keys that Media3 turns into a foreground start. */
    fun isPlayKey(intent: Intent): Boolean {
        if (intent.action != Intent.ACTION_MEDIA_BUTTON) return false
        val keyEvent = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            ?: return false
        return keyEvent.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY ||
            keyEvent.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
            keyEvent.keyCode == KeyEvent.KEYCODE_HEADSETHOOK
    }

    /** False when unknown (before Android 10): entering the foreground twice does no harm. */
    fun isInForeground(service: Service): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && service.foregroundServiceType != 0
}
