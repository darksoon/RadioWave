// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave

import android.app.Activity
import android.os.Bundle
import android.util.Log
import androidx.core.content.ContextCompat
import de.darksoon.radiowave.core.data.crash.CrashRecorder
import de.darksoon.radiowave.core.data.crash.CrashStep
import de.darksoon.radiowave.core.player.PlaybackServiceIntents
import de.darksoon.radiowave.core.ui.shortcut.StationShortcuts

/**
 * Invisible hop between a launcher shortcut / the quick-settings tile and the playback
 * service. Since Android 12 a `mediaPlayback` foreground service may not be started from
 * the background, and since Android 17 background audio needs a service with while-in-use
 * rights. Both are given when the service is started while an activity of the app is in
 * the foreground — which this activity is for a moment, without showing any UI. Playback
 * then follows the normal path (WidgetPlaybackRequests → RadioPlayerManager), so the
 * Wi-Fi-only rule and stream quality apply unchanged.
 *
 * Not exported: launchers start shortcut intents on behalf of the app, and the tile uses
 * its own PendingIntent, so no other app can trigger playback through it.
 */
class PlaybackTrampolineActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val source = intent
        val serviceIntent = when (source?.action) {
            StationShortcuts.ACTION_PLAY_STATION -> PlaybackServiceIntents.playStation(
                context = this,
                station = source,
                origin = PlaybackServiceIntents.ORIGIN_SHORTCUT,
            )
            StationShortcuts.ACTION_RESUME -> PlaybackServiceIntents.resume(this, PlaybackServiceIntents.ORIGIN_TILE)
            else -> null
        }
        if (serviceIntent != null && savedInstanceState == null) {
            CrashRecorder.step(CrashStep.ASK_FGS_SHORTCUT_OR_TILE)
            runCatching { ContextCompat.startForegroundService(this, serviceIntent) }
                .onFailure { error -> Log.w(TAG, "Could not start playback", error) }
        }
        finish()
    }

    private companion object {
        const val TAG = "PlaybackTrampoline"
    }
}
