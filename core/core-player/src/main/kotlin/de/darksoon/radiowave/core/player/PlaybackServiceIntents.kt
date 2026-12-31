// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import de.darksoon.radiowave.core.model.StationShortcutIds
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

    /**
     * Play the station with [EXTRA_STATION_UUID] (home-screen shortcut): the favourite with
     * that id if there is one, otherwise the station described by the extras
     * ([EXTRA_STATION_NAME], [EXTRA_STREAM_URL], …), e.g. a recently played station.
     */
    const val ACTION_PLAY_STATION = "de.darksoon.radiowave.action.PLAY_STATION"

    /**
     * Invisible activity (app module) that starts this service for shortcuts and the tile.
     * It runs in its own task that is gone as soon as it finishes — the service must not
     * treat that as "app swiped away" (see [isSideTask]).
     */
    const val TRAMPOLINE_ACTIVITY_CLASS = "de.darksoon.radiowave.PlaybackTrampolineActivity"

    /** Full-screen radio alarm (app module). Also a task of its own, excluded from recents. */
    const val ALARM_ACTIVITY_CLASS = "de.darksoon.radiowave.AlarmRingingActivity"

    /**
     * True when a removed task was only the playback trampoline or the full-screen alarm. These
     * tasks are excluded from recents, so Android removes them by itself (finished, or left for
     * another app) and calls onTaskRemoved() — which the playback service otherwise answers with
     * stop() ("swiped away"), killing the playback just started or silencing the alarm.
     */
    fun isSideTask(rootIntent: Intent?): Boolean =
        rootIntent?.component?.className.let { it == TRAMPOLINE_ACTIVITY_CLASS || it == ALARM_ACTIVITY_CLASS }

    /** Radio alarm fired (AlarmManager.setAlarmClock, see [AlarmScheduler]). */
    const val ACTION_ALARM = "de.darksoon.radiowave.action.ALARM"

    /**
     * The app's own player starts the service with a plain startService(): no foreground needed
     * yet, Media3 takes care of that once something plays.
     */
    const val ACTION_APP_START = "de.darksoon.radiowave.action.APP_START"

    const val EXTRA_STATION_UUID = StationShortcutIds.EXTRA_STATION_UUID
    const val EXTRA_STATION_NAME = StationShortcutIds.EXTRA_STATION_NAME
    const val EXTRA_STREAM_URL = StationShortcutIds.EXTRA_STREAM_URL
    const val EXTRA_FAVICON_URL = StationShortcutIds.EXTRA_FAVICON_URL
    const val EXTRA_HOMEPAGE_URL = StationShortcutIds.EXTRA_HOMEPAGE_URL
    const val EXTRA_COUNTRY = StationShortcutIds.EXTRA_COUNTRY

    /**
     * Where a start request came from ([ORIGIN_SHORTCUT], [ORIGIN_TILE], [ORIGIN_BLUETOOTH]).
     * Only changes the feedback, never the playback rules.
     */
    const val EXTRA_ORIGIN = "de.darksoon.radiowave.extra.ORIGIN"
    const val ORIGIN_SHORTCUT = "shortcut"
    const val ORIGIN_TILE = "tile"
    const val ORIGIN_BLUETOOTH = "bluetooth"

    /** On [ACTION_PLAY_STATION]: the programme reminder whose notification started it. */
    const val EXTRA_REMINDER_ID = "de.darksoon.radiowave.extra.REMINDER_ID"

    /** On [ACTION_ALARM]: this is a snoozed alarm ringing again, not the regular one. */
    const val EXTRA_SNOOZE = "de.darksoon.radiowave.extra.ALARM_SNOOZE"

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

    /** See [ACTION_APP_START]. For startService() only, never startForegroundService(). */
    fun appStart(context: Context): Intent = Intent(ACTION_APP_START).setComponent(serviceComponent(context))

    fun playFavorite(context: Context, stationUuid: String, origin: String? = null): Intent =
        Intent(ACTION_PLAY_FAVORITE)
            .setComponent(serviceComponent(context))
            .putExtra(EXTRA_STATION_UUID, stationUuid)
            .apply { origin?.let { putExtra(EXTRA_ORIGIN, it) } }
            .putExtra(EXTRA_TOKEN, token(context))

    /** See [ACTION_PLAY_STATION]; [station] extras are copied from a shortcut intent. */
    fun playStation(context: Context, station: Intent, origin: String? = null): Intent =
        Intent(ACTION_PLAY_STATION)
            .setComponent(serviceComponent(context))
            .apply {
                STATION_EXTRAS.forEach { key -> station.getStringExtra(key)?.let { putExtra(key, it) } }
                origin?.let { putExtra(EXTRA_ORIGIN, it) }
            }
            .putExtra(EXTRA_TOKEN, token(context))

    /** Copies the station description of [ACTION_PLAY_STATION] into [target]. */
    fun putStationExtras(
        target: Intent,
        uuid: String,
        name: String,
        streamUrl: String,
        faviconUrl: String?,
        homepageUrl: String?,
        country: String?,
    ): Intent = target
        .putExtra(EXTRA_STATION_UUID, uuid)
        .putExtra(EXTRA_STATION_NAME, name)
        .putExtra(EXTRA_STREAM_URL, streamUrl)
        .apply {
            faviconUrl?.let { putExtra(EXTRA_FAVICON_URL, it) }
            homepageUrl?.let { putExtra(EXTRA_HOMEPAGE_URL, it) }
            country?.let { putExtra(EXTRA_COUNTRY, it) }
        }

    private val STATION_EXTRAS = listOf(
        EXTRA_STATION_UUID,
        EXTRA_STATION_NAME,
        EXTRA_STREAM_URL,
        EXTRA_FAVICON_URL,
        EXTRA_HOMEPAGE_URL,
        EXTRA_COUNTRY,
    )

    fun resume(context: Context, origin: String? = null): Intent =
        Intent(ACTION_RESUME)
            .setComponent(serviceComponent(context))
            .apply { origin?.let { putExtra(EXTRA_ORIGIN, it) } }
            .putExtra(EXTRA_TOKEN, token(context))

    fun alarm(context: Context, snooze: Boolean = false): Intent =
        Intent(ACTION_ALARM)
            .setComponent(serviceComponent(context))
            .putExtra(EXTRA_TOKEN, token(context))
            .apply { if (snooze) putExtra(EXTRA_SNOOZE, true) }
}
