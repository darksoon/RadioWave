// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import java.security.MessageDigest
import java.security.SecureRandom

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

    /** Radio alarm fired (AlarmManager.setAlarmClock, see [AlarmScheduler]). */
    const val ACTION_ALARM = "de.darksoon.radiowave.action.ALARM"

    /** Stop button of the alarm notification (stops the stream or the fallback tone). */
    const val ACTION_ALARM_STOP = "de.darksoon.radiowave.action.ALARM_STOP"

    const val EXTRA_STATION_UUID = "de.darksoon.radiowave.extra.STATION_UUID"

    /**
     * Per-install secret carried by every widget intent. The playback service is exported
     * (Android Auto binds to it), so without this any app could send these actions and
     * start playback without a widget tap.
     */
    const val EXTRA_TOKEN = "de.darksoon.radiowave.extra.WIDGET_TOKEN"

    private const val PREFS = "widget_intents"
    private const val KEY_TOKEN = "token"

    @Volatile
    private var cachedToken: String? = null

    private fun token(context: Context): String {
        cachedToken?.let { return it }
        synchronized(this) {
            cachedToken?.let { return it }
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val token = prefs.getString(KEY_TOKEN, null) ?: ByteArray(24)
                .also { SecureRandom().nextBytes(it) }
                .joinToString("") { "%02x".format(it) }
                .also { prefs.edit().putString(KEY_TOKEN, it).apply() }
            cachedToken = token
            return token
        }
    }

    /** True when [intent] carries this install's widget token. */
    fun isTrusted(context: Context, intent: Intent): Boolean {
        val given = intent.getStringExtra(EXTRA_TOKEN) ?: return false
        return MessageDigest.isEqual(given.toByteArray(), token(context).toByteArray())
    }

    fun serviceComponent(context: Context): ComponentName =
        ComponentName(context.packageName, SERVICE_CLASS)

    fun playFavorite(context: Context, stationUuid: String): Intent =
        Intent(ACTION_PLAY_FAVORITE)
            .setComponent(serviceComponent(context))
            .putExtra(EXTRA_STATION_UUID, stationUuid)
            .putExtra(EXTRA_TOKEN, token(context))

    fun resume(context: Context): Intent =
        Intent(ACTION_RESUME)
            .setComponent(serviceComponent(context))
            .putExtra(EXTRA_TOKEN, token(context))

    fun alarm(context: Context): Intent =
        Intent(ACTION_ALARM)
            .setComponent(serviceComponent(context))
            .putExtra(EXTRA_TOKEN, token(context))

    fun alarmStop(context: Context): Intent =
        Intent(ACTION_ALARM_STOP)
            .setComponent(serviceComponent(context))
            .putExtra(EXTRA_TOKEN, token(context))
}
