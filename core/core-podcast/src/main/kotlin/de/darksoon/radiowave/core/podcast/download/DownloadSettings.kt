// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * "Downloads also over mobile data" (off by default: episodes are only downloaded on Wi-Fi /
 * unmetered connections). Independent of the playback setting "Allow mobile data".
 */
class DownloadSettings(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _allowMobileData = MutableStateFlow(prefs.getBoolean(KEY_ALLOW_MOBILE_DATA, false))
    val allowMobileData: StateFlow<Boolean> = _allowMobileData.asStateFlow()

    fun setAllowMobileData(allowed: Boolean) {
        prefs.edit { putBoolean(KEY_ALLOW_MOBILE_DATA, allowed) }
        _allowMobileData.value = allowed
    }

    private val _cleanupRules = MutableStateFlow(
        CleanupRules(
            deletePlayed = prefs.getBoolean(KEY_DELETE_PLAYED, false),
            keepPerPodcast = prefs.getInt(KEY_KEEP_PER_PODCAST, 0),
            maxBytes = prefs.getLong(KEY_MAX_BYTES, 0L),
            includeManual = prefs.getBoolean(KEY_INCLUDE_MANUAL, false),
        ).sanitized(),
    )

    /** Automatic cleanup of downloads; all off by default. */
    val cleanupRules: StateFlow<CleanupRules> = _cleanupRules.asStateFlow()

    fun setCleanupRules(rules: CleanupRules) {
        val valid = rules.sanitized()
        prefs.edit {
            putBoolean(KEY_DELETE_PLAYED, valid.deletePlayed)
            putInt(KEY_KEEP_PER_PODCAST, valid.keepPerPodcast)
            putLong(KEY_MAX_BYTES, valid.maxBytes)
            putBoolean(KEY_INCLUDE_MANUAL, valid.includeManual)
        }
        _cleanupRules.value = valid
    }

    private companion object {
        const val PREFS_NAME = "podcast_downloads"
        const val KEY_ALLOW_MOBILE_DATA = "allow_mobile_data"
        const val KEY_DELETE_PLAYED = "cleanup_delete_played"
        const val KEY_KEEP_PER_PODCAST = "cleanup_keep_per_podcast"
        const val KEY_MAX_BYTES = "cleanup_max_bytes"
        const val KEY_INCLUDE_MANUAL = "cleanup_include_manual"
    }
}
