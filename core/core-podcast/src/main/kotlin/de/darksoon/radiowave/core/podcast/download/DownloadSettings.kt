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

    private companion object {
        const val PREFS_NAME = "podcast_downloads"
        const val KEY_ALLOW_MOBILE_DATA = "allow_mobile_data"
    }
}
