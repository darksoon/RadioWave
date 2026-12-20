// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.coordination

import android.content.Context

/**
 * Remembers which player (radio or podcast) the user started last, across process death.
 * Resume with a media button after the app was closed continues exactly that source.
 */
interface PlaybackSourceMemory {
    fun lastSource(): PlaybackSource?
    fun remember(source: PlaybackSource)

    companion object {
        /** Remembers nothing (tests and code paths without persistence). */
        val NONE = object : PlaybackSourceMemory {
            override fun lastSource(): PlaybackSource? = null
            override fun remember(source: PlaybackSource) = Unit
        }
    }
}

/** [PlaybackSourceMemory] in a small private SharedPreferences file. */
class SharedPreferencesPlaybackSourceMemory(context: Context) : PlaybackSourceMemory {

    private val prefs by lazy { context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    @Volatile private var cached: PlaybackSource? = null

    override fun lastSource(): PlaybackSource? =
        cached ?: PlaybackSource.parse(prefs.getString(KEY_LAST_SOURCE, null)).also { cached = it }

    override fun remember(source: PlaybackSource) {
        if (cached == source) return
        cached = source
        prefs.edit().putString(KEY_LAST_SOURCE, source.name).apply()
    }

    private companion object {
        const val PREFS_NAME = "playback_source"
        const val KEY_LAST_SOURCE = "last_source"
    }
}
