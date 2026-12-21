// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * "Podcast suggestions" (on by default): whether the podcasts tab loads the feeds that
 * followed shows recommend and the charts of their genres on its own.
 */
class DiscoverSettings(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _suggestionsEnabled = MutableStateFlow(prefs.getBoolean(KEY_SUGGESTIONS, true))
    val suggestionsEnabled: StateFlow<Boolean> = _suggestionsEnabled.asStateFlow()

    fun setSuggestionsEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_SUGGESTIONS, enabled) }
        _suggestionsEnabled.value = enabled
    }

    private companion object {
        const val PREFS_NAME = "podcast_discover"
        const val KEY_SUGGESTIONS = "suggestions_enabled"
    }
}
