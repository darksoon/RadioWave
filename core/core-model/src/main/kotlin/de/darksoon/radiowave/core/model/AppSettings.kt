// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

/**
 * Shared app settings keys for lightweight local preferences.
 */
object AppSettings {
    const val PREFS_NAME = "radiowave_settings"

    const val KEY_VISUALIZER_ENABLED = "visualizer_enabled"
    const val KEY_PAUSE_FOR_NAVIGATION = "pause_for_navigation"
    const val KEY_HOME_GENRES = "home_genres"
    const val KEY_HOME_START_GENRE = "home_start_genre"
    const val KEY_HOME_SHOW_FREQUENT = "home_show_frequent"
    const val KEY_HOME_SHOW_PODCASTS = "home_show_podcasts"
    const val KEY_HOME_SHOW_RECENT = "home_show_recent"
    const val KEY_HOME_SHOW_DISCOVER = "home_show_discover"

    const val KEY_THEME_MODE = "theme_mode"
    const val KEY_APP_LANGUAGE = "app_language"
    const val KEY_DYNAMIC_COLORS = "dynamic_colors"

    const val KEY_SHOW_MINIPLAYER_METADATA = "show_miniplayer_metadata"
    const val KEY_KEEP_SCREEN_ON_FULLSCREEN = "keep_screen_on_fullscreen"
    const val KEY_SHOW_QUICK_TOASTS = "show_quick_toasts"
    const val KEY_SHOW_INSECURE_STREAMS = "show_insecure_streams"
    const val KEY_NOTIFICATION_SHOW_PLAY_PAUSE = "notification_show_play_pause"
    const val KEY_NOTIFICATION_SHOW_STOP = "notification_show_stop"
    const val KEY_NOTIFICATION_SHOW_PREVIOUS = "notification_show_previous"
    const val KEY_NOTIFICATION_SHOW_NEXT = "notification_show_next"
    const val KEY_NOTIFICATION_SHOW_SAVE_SONG = "notification_show_save_song"
    /** One of [MusicApp.id]. */
    const val KEY_MUSIC_APP = "music_app"

    const val KEY_DEFAULT_AUDIO_QUALITY = "default_audio_quality"
    // getrennte Auto-Qualität (nur low/medium/high erlaubt, siehe SettingsRepository).
    const val KEY_WIFI_AUDIO_QUALITY = "wifi_audio_quality"
    const val KEY_MOBILE_AUDIO_QUALITY = "mobile_audio_quality"
    const val KEY_EQ_PRESET = "eq_preset"
    const val KEY_ALLOW_MOBILE_DATA = "allow_mobile_data"
    const val KEY_BUFFER_PROFILE = "buffer_profile"
    const val KEY_TIMESHIFT_GUARD = "timeshift_guard"
    // Rewinding the live stream; off until the user turns it on.
    const val KEY_REWIND_ENABLED = "rewind_enabled"
    const val KEY_REWIND_WINDOW_MINUTES = "rewind_window_minutes"
    const val KEY_REWIND_WHILE_PAUSED = "rewind_while_paused"
    const val KEY_THERMAL_MODE = "thermal_mode"
    const val KEY_PRELOAD_NEIGHBORS = "preload_neighbor_stations"
    const val KEY_AUTO_PLAY_ON_ANDROID_AUTO_CONNECT = "auto_play_on_android_auto_connect"
    const val KEY_AUTO_PLAY_ON_APP_START = "auto_play_on_app_start"
    // Media3 playback resumption: play on a headset/Bluetooth device or the system media
    // card restarts the last station even when the app process is gone.
    const val KEY_RESUME_ON_MEDIA_BUTTON = "resume_on_media_button"
    // Radio alarm ("Wecker"): time, days (AlarmSchedule mask), station, volume ramp.
    const val KEY_ALARM_ENABLED = "alarm_enabled"
    const val KEY_ALARM_HOUR = "alarm_hour"
    const val KEY_ALARM_MINUTE = "alarm_minute"
    const val KEY_ALARM_DAYS = "alarm_days"
    const val KEY_ALARM_STATION_UUID = "alarm_station_uuid"
    const val KEY_ALARM_RAMP_UP = "alarm_ramp_up"
    const val KEY_ALARM_SNOOZE_MINUTES = "alarm_snooze_minutes"
    // Media volume (percent) the alarm sets; restored on "Off".
    const val KEY_ALARM_VOLUME_PERCENT = "alarm_volume_percent"
    // Alarm prefers the built-in speaker even with headphones / Bluetooth connected.
    const val KEY_ALARM_SPEAKER = "alarm_speaker"
    const val KEY_RESTORE_LAST_VIEW = "restore_last_view"
    const val KEY_LAST_VIEW_ROUTE = "last_view_route"
    const val KEY_LAST_VIEW_PLAYER_OPEN = "last_view_player_open"
    const val KEY_LIMIT_ANDROID_AUTO_QUALITY = "limit_android_auto_quality"
    const val KEY_CONFIRM_REMOVE_FAVORITE = "confirm_remove_favorite"
    const val KEY_REPORT_STATION_CLICKS = "report_station_clicks"
    const val KEY_ONLINE_COVER_LOOKUP = "online_cover_lookup"
    // Fallback for missing station logos: read the logo from the station's homepage.
    const val KEY_HOMEPAGE_LOGO_LOOKUP = "homepage_logo_lookup"
    // Local per-station song history ("Zuletzt gespielt"); never leaves the device.
    const val KEY_SONG_HISTORY_ENABLED = "song_history_enabled"
    // Local listening statistics; off until the user turns them on, never leave the device.
    const val KEY_LISTENING_STATS_ENABLED = "listening_stats_enabled"
    // Offer to send a report after a crash; off also means that nothing is recorded.
    const val KEY_ASK_AFTER_CRASH = "ask_after_crash"
    // Hint on Home when there is a newer version.
    const val KEY_UPDATE_HINTS = "update_hints"
    const val KEY_FIRST_RUN_ONBOARDING_DONE = "first_run_onboarding_done"
    const val KEY_STATION_MIRROR_ENABLED = "station_mirror_enabled"
    const val KEY_STATION_MIRROR_INTERVAL_HOURS = "station_mirror_interval_hours"
    const val KEY_STATION_MIRROR_WIFI_ONLY = "station_mirror_wifi_only"
    const val KEY_STATION_MIRROR_LAST_SYNC_AT = "station_mirror_last_sync_at"
    const val KEY_STATION_MIRROR_STATION_COUNT = "station_mirror_station_count"
    const val KEY_LAST_STATION_UUID = "last_station_uuid"
    const val KEY_LAST_STATION_NAME = "last_station_name"
    const val KEY_LAST_STATION_STREAM_URL = "last_station_stream_url"
    const val KEY_LAST_STATION_FAVICON_URL = "last_station_favicon_url"
    const val KEY_LAST_STATION_COUNTRY = "last_station_country"

    const val THEME_SYSTEM = "system"
    const val THEME_DARK = "dark"
    const val THEME_LIGHT = "light"
    const val LANGUAGE_SYSTEM = "system"
    const val LANGUAGE_DE = "de"
    const val LANGUAGE_EN = "en"

    const val QUALITY_AUTO = "auto"
    const val QUALITY_LOW = "low"
    const val QUALITY_MEDIUM = "medium"
    const val QUALITY_HIGH = "high"

    const val EQ_PRESET_FLAT = "flat"
    const val EQ_PRESET_BASS_BOOST = "bass_boost"
    const val EQ_PRESET_TREBLE_BOOST = "treble_boost"
    const val EQ_PRESET_VOCAL = "vocal"

    const val BUFFER_SMALL = "small"
    const val BUFFER_MEDIUM = "medium"
    const val BUFFER_LARGE = "large"

    const val DEFAULT_REWIND_WINDOW = 30

    /** Minutes that can be rewound. */
    val REWIND_WINDOWS = listOf(15, 30, 60)

    fun sanitizeRewindWindow(minutes: Int): Int =
        minutes.takeIf { it in REWIND_WINDOWS } ?: DEFAULT_REWIND_WINDOW

    /** Upper limit of the rewind buffer: 40, 80 or 160 MB, enough for 320 kbit/s. */
    fun rewindStorageMegabytes(minutes: Int): Int = (minutes * 8 + 2) / 3
}

