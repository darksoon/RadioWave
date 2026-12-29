// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player

/** Shows the previous/next stations as the player's playlist (Android Auto's queue). */
internal object AutoQueuePlaylist {
    /**
     * [items] with the just started station at [startIndex]. Its stream is already connecting:
     * the others are put around it. Replacing the whole playlist would drop that connection
     * and open a second one. Never prepares the player.
     */
    fun show(player: Player, items: List<MediaItem>, startIndex: Int) {
        val selected = items[startIndex]
        val runsAlready = player.mediaItemCount == 1 &&
            player.currentMediaItem?.localConfiguration?.uri == selected.localConfiguration?.uri
        if (!runsAlready) {
            player.setMediaItems(items, startIndex, C.TIME_UNSET)
            return
        }
        // Same address: only id and texts change, the stream goes on.
        player.replaceMediaItem(0, selected)
        player.addMediaItems(items.drop(startIndex + 1))
        player.addMediaItems(0, items.take(startIndex))
    }
}
