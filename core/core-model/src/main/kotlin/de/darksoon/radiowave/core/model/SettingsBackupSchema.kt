// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Which stored settings go into a full backup, and what each may contain. A backup is a foreign
 * file: a key that is not listed here or a value the settings don't offer is dropped.
 *
 * Every `AppSettings.KEY_…` must be in [settings], [alarm] or [notInBackup]; a test checks it.
 */
object SettingsBackupSchema {

    /** Turns the JSON value into the value to store (Boolean, Int or String), or null if it is not allowed. */
    fun interface Rule {
        fun read(value: JsonPrimitive): Any?
    }

    private val onOff = Rule { if (it.isString) null else it.booleanOrNull }
    private fun oneOf(vararg allowed: String) = Rule { value -> text(value)?.takeIf { it in allowed } }
    private fun number(isAllowed: (Int) -> Boolean) =
        Rule { value -> if (value.isString) null else value.intOrNull?.takeIf(isAllowed) }

    private fun text(value: JsonPrimitive): String? = if (value.isString) value.contentOrNull else null

    private val fixedQuality = oneOf(AppSettings.QUALITY_LOW, AppSettings.QUALITY_MEDIUM, AppSettings.QUALITY_HIGH)

    val settings: Map<String, Rule> = mapOf(
        AppSettings.KEY_VISUALIZER_ENABLED to onOff,
        AppSettings.KEY_PAUSE_FOR_NAVIGATION to onOff,
        AppSettings.KEY_HOME_GENRES to Rule { value ->
            text(value)?.split(",")?.takeIf { genres -> genres.any { it in HomeGenres.ALL } }
                ?.let { HomeGenres.sanitize(it).joinToString(",") }
        },
        AppSettings.KEY_HOME_START_GENRE to oneOf(*HomeGenres.ALL.toTypedArray()),
        AppSettings.KEY_HOME_SHOW_RECENT to onOff,
        AppSettings.KEY_HOME_SHOW_DISCOVER to onOff,
        // Home sections and rewinding, also new in 1.1.0.
        "home_show_frequent" to onOff,
        "home_show_podcasts" to onOff,
        "rewind_enabled" to onOff,
        "rewind_window_minutes" to number { it in listOf(15, 30, 60) },
        "rewind_while_paused" to onOff,
        AppSettings.KEY_THEME_MODE to oneOf(AppSettings.THEME_SYSTEM, AppSettings.THEME_DARK, AppSettings.THEME_LIGHT),
        AppSettings.KEY_APP_LANGUAGE to oneOf(AppSettings.LANGUAGE_SYSTEM, AppSettings.LANGUAGE_DE, AppSettings.LANGUAGE_EN),
        AppSettings.KEY_DYNAMIC_COLORS to onOff,
        AppSettings.KEY_SHOW_MINIPLAYER_METADATA to onOff,
        AppSettings.KEY_KEEP_SCREEN_ON_FULLSCREEN to onOff,
        AppSettings.KEY_SHOW_QUICK_TOASTS to onOff,
        AppSettings.KEY_SHOW_INSECURE_STREAMS to onOff,
        AppSettings.KEY_NOTIFICATION_SHOW_PLAY_PAUSE to onOff,
        AppSettings.KEY_NOTIFICATION_SHOW_STOP to onOff,
        AppSettings.KEY_NOTIFICATION_SHOW_PREVIOUS to onOff,
        AppSettings.KEY_NOTIFICATION_SHOW_NEXT to onOff,
        AppSettings.KEY_NOTIFICATION_SHOW_SAVE_SONG to onOff,
        AppSettings.KEY_MUSIC_APP to oneOf(*MusicApp.entries.map { it.id }.toTypedArray()),
        AppSettings.KEY_DEFAULT_AUDIO_QUALITY to oneOf(
            AppSettings.QUALITY_AUTO, AppSettings.QUALITY_LOW, AppSettings.QUALITY_MEDIUM, AppSettings.QUALITY_HIGH,
        ),
        AppSettings.KEY_WIFI_AUDIO_QUALITY to fixedQuality,
        AppSettings.KEY_MOBILE_AUDIO_QUALITY to fixedQuality,
        AppSettings.KEY_EQ_PRESET to oneOf(
            AppSettings.EQ_PRESET_FLAT, AppSettings.EQ_PRESET_BASS_BOOST,
            AppSettings.EQ_PRESET_TREBLE_BOOST, AppSettings.EQ_PRESET_VOCAL,
        ),
        AppSettings.KEY_ALLOW_MOBILE_DATA to onOff,
        AppSettings.KEY_BUFFER_PROFILE to oneOf(AppSettings.BUFFER_SMALL, AppSettings.BUFFER_MEDIUM, AppSettings.BUFFER_LARGE),
        AppSettings.KEY_TIMESHIFT_GUARD to onOff,
        AppSettings.KEY_THERMAL_MODE to onOff,
        AppSettings.KEY_PRELOAD_NEIGHBORS to onOff,
        AppSettings.KEY_AUTO_PLAY_ON_ANDROID_AUTO_CONNECT to onOff,
        AppSettings.KEY_AUTO_PLAY_ON_APP_START to onOff,
        AppSettings.KEY_RESUME_ON_MEDIA_BUTTON to onOff,
        AppSettings.KEY_RESTORE_LAST_VIEW to onOff,
        AppSettings.KEY_LIMIT_ANDROID_AUTO_QUALITY to onOff,
        AppSettings.KEY_CONFIRM_REMOVE_FAVORITE to onOff,
        AppSettings.KEY_REPORT_STATION_CLICKS to onOff,
        AppSettings.KEY_ONLINE_COVER_LOOKUP to onOff,
        AppSettings.KEY_HOMEPAGE_LOGO_LOOKUP to onOff,
        AppSettings.KEY_SONG_HISTORY_ENABLED to onOff,
        AppSettings.KEY_ASK_AFTER_CRASH to onOff,
        AppSettings.KEY_UPDATE_HINTS to onOff,
        AppSettings.KEY_STATION_MIRROR_ENABLED to onOff,
        AppSettings.KEY_STATION_MIRROR_INTERVAL_HOURS to number { it in listOf(0, 24, 168) },
        AppSettings.KEY_STATION_MIRROR_WIFI_ONLY to onOff,
    )

    val alarm: Map<String, Rule> = mapOf(
        AppSettings.KEY_ALARM_ENABLED to onOff,
        AppSettings.KEY_ALARM_HOUR to number { it in 0..23 },
        AppSettings.KEY_ALARM_MINUTE to number { it in 0..59 },
        AppSettings.KEY_ALARM_DAYS to number { it in AlarmSchedule.DAYS_NONE..AlarmSchedule.DAYS_ALL },
        AppSettings.KEY_ALARM_STATION_UUID to Rule { value ->
            text(value)?.takeIf { it.isNotBlank() && it.length <= 128 && it.none(Char::isISOControl) }
        },
        AppSettings.KEY_ALARM_RAMP_UP to onOff,
        AppSettings.KEY_ALARM_SNOOZE_MINUTES to number { it in AlarmSchedule.SNOOZE_MINUTES },
        AppSettings.KEY_ALARM_VOLUME_PERCENT to number { it in AlarmSchedule.VOLUME_PERCENTS },
        AppSettings.KEY_ALARM_SPEAKER to onOff,
    )

    val notInBackup: Set<String> = setOf(
        // What happened on this device, not what the user chose.
        AppSettings.KEY_LAST_VIEW_ROUTE,
        AppSettings.KEY_LAST_VIEW_PLAYER_OPEN,
        AppSettings.KEY_FIRST_RUN_ONBOARDING_DONE,
        AppSettings.KEY_STATION_MIRROR_LAST_SYNC_AT,
        AppSettings.KEY_STATION_MIRROR_STATION_COUNT,
        // The station heard last belongs to the history.
        AppSettings.KEY_LAST_STATION_UUID,
        AppSettings.KEY_LAST_STATION_NAME,
        AppSettings.KEY_LAST_STATION_STREAM_URL,
        AppSettings.KEY_LAST_STATION_FAVICON_URL,
        AppSettings.KEY_LAST_STATION_COUNTRY,
        // Opt-in: goes with the statistics themselves, which the user has to choose.
        AppSettings.KEY_LISTENING_STATS_ENABLED,
    )

    /** The allowed entries of [values], ready to be stored. */
    fun read(values: JsonObject, rules: Map<String, Rule>): Map<String, Any> =
        buildMap {
            for ((key, value) in values) {
                val primitive = value as? JsonPrimitive ?: continue
                rules[key]?.read(primitive)?.let { put(key, it) }
            }
        }

    /** [values] with only the allowed entries, still as JSON. */
    fun keepAllowed(values: JsonObject, rules: Map<String, Rule>): JsonObject {
        val allowed = read(values, rules)
        return JsonObject(values.filterKeys { it in allowed })
    }

    /** Stored values (Boolean, Int, String) as JSON; anything the rules don't allow is left out. */
    fun write(values: Map<String, Any>, rules: Map<String, Rule>): JsonObject {
        val entries = values.mapNotNull { (key, value) ->
            val json: JsonElement = when (value) {
                is Boolean -> JsonPrimitive(value)
                is Int -> JsonPrimitive(value)
                is String -> JsonPrimitive(value)
                else -> return@mapNotNull null
            }
            key to json
        }.toMap()
        return keepAllowed(JsonObject(entries), rules)
    }
}
