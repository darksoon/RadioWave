// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * Start intents for the unified Media3 playback service, used by surfaces outside the app
 * UI (home-screen widget). They are meant to be wrapped in a foreground-service
 * PendingIntent: the user's tap starts the `mediaPlayback` foreground service directly, so
 * it gets while-in-use capabilities and Android 17's background-audio hardening lets it
 * request audio focus and play. The service then starts playback through
 * [RadioPlayerManager], i.e. with the same data policy (mobile-data lock, stream quality)
 * as a start from inside the app.
 */
object PlaybackServiceIntents {
    /** Same class the player controller binds to (lives in the auto module). */
    const val SERVICE_CLASS = "de.darksoon.radiowave.auto.RadioWaveAutoService"

    /** Play the favorite with [EXTRA_STATION_UUID]. */
    const val ACTION_PLAY_FAVORITE = "de.darksoon.radiowave.action.WIDGET_PLAY_FAVORITE"

    /** Resume the current station, or the last played one when nothing is loaded. */
    const val ACTION_RESUME = "de.darksoon.radiowave.action.WIDGET_RESUME"

    const val EXTRA_STATION_UUID = "de.darksoon.radiowave.extra.STATION_UUID"

    fun serviceComponent(context: Context): ComponentName =
        ComponentName(context.packageName, SERVICE_CLASS)

    fun playFavorite(context: Context, stationUuid: String): Intent =
        Intent(ACTION_PLAY_FAVORITE)
            .setComponent(serviceComponent(context))
            .putExtra(EXTRA_STATION_UUID, stationUuid)

    fun resume(context: Context): Intent =
        Intent(ACTION_RESUME).setComponent(serviceComponent(context))
}
