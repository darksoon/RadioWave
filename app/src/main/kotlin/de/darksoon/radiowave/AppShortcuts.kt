// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

object AppShortcuts {
    private const val TAG = "AppShortcuts"

    // Station shortcuts use ranks 0..3 (StationShortcuts.MAX_RECENT).
    private const val FIXED_RANK_START = 10

    /**
     * Search is a static shortcut (res/xml/shortcuts.xml) and must not be touched through
     * the API (an ID shared with a manifest shortcut throws). Favourites, player and
     * settings are dynamic and ranked after the station shortcuts, so the last played
     * stations are what launchers show first.
     */
    fun sync(context: Context) {
        val shortcuts = listOf(
            shortcut(
                context = context,
                id = "open_favorites",
                shortLabel = context.getString(R.string.shortcut_favorites_short),
                longLabel = context.getString(R.string.shortcut_favorites_long),
                action = ACTION_OPEN_FAVORITES,
                rank = FIXED_RANK_START,
            ),
            shortcut(
                context = context,
                id = "open_player",
                shortLabel = context.getString(R.string.shortcut_player_short),
                longLabel = context.getString(R.string.shortcut_player_long),
                action = ACTION_OPEN_PLAYER,
                rank = FIXED_RANK_START + 1,
            ),
            shortcut(
                context = context,
                id = "open_settings",
                shortLabel = context.getString(R.string.shortcut_settings_short),
                longLabel = context.getString(R.string.shortcut_settings_long),
                action = ACTION_OPEN_SETTINGS,
                rank = FIXED_RANK_START + 2,
            ),
        )

        runCatching {
            // Only replace these; the station shortcuts (StationShortcuts) stay.
            ShortcutManagerCompat.removeDynamicShortcuts(context, shortcuts.map { it.id })
            ShortcutManagerCompat.addDynamicShortcuts(context, shortcuts)
        }.onFailure { error ->
            Log.w(TAG, "Skipping dynamic shortcut sync", error)
        }
    }

    private fun shortcut(
        context: Context,
        id: String,
        shortLabel: String,
        longLabel: String,
        action: String,
        rank: Int,
    ): ShortcutInfoCompat {
        val intent = Intent(context, MainActivity::class.java).apply {
            this.action = action
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(shortLabel)
            .setLongLabel(longLabel)
            .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
            .setIntent(intent)
            .setRank(rank)
            .build()
    }
}

