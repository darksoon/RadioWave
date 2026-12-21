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

    /** Static shortcuts in res/xml/shortcuts.xml (search) — they count against the limit. */
    private const val MANIFEST_SHORTCUTS = 1

    /**
     * Publishes the whole dynamic set in one call: the last played [stations] first (rank
     * 0..n-1), then favourites, player and settings. One call instead of incremental pushes,
     * because ShortcutManager renumbers ranks on every push/add (the emulator showed station
     * ranks 0 and 4 with the app shortcuts in between). Pinned shortcuts are not affected.
     *
     * Search is a static shortcut and must not be touched through the API (an ID shared
     * with a manifest shortcut throws). Favourites, player and settings were static
     * shortcuts up to 1.0.23 under the IDs open_*; a copy pinned back then stays a disabled
     * manifest shortcut, so the dynamic ones need new IDs (dyn_*) or every update throws.
     */
    fun sync(context: Context, stations: List<ShortcutInfoCompat>) {
        val fixedRankStart = stations.size
        val shortcuts = listOf(
            shortcut(
                context = context,
                id = "dyn_favorites",
                shortLabel = context.getString(R.string.shortcut_favorites_short),
                longLabel = context.getString(R.string.shortcut_favorites_long),
                action = ACTION_OPEN_FAVORITES,
                rank = fixedRankStart,
            ),
            shortcut(
                context = context,
                id = "dyn_player",
                shortLabel = context.getString(R.string.shortcut_player_short),
                longLabel = context.getString(R.string.shortcut_player_long),
                action = ACTION_OPEN_PLAYER,
                rank = fixedRankStart + 1,
            ),
            shortcut(
                context = context,
                id = "dyn_settings",
                shortLabel = context.getString(R.string.shortcut_settings_short),
                longLabel = context.getString(R.string.shortcut_settings_long),
                action = ACTION_OPEN_SETTINGS,
                rank = fixedRankStart + 2,
            ),
        )

        runCatching {
            val limit = (ShortcutManagerCompat.getMaxShortcutCountPerActivity(context) - MANIFEST_SHORTCUTS)
                .coerceAtLeast(0)
            ShortcutManagerCompat.setDynamicShortcuts(context, (stations + shortcuts).take(limit))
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

