// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AutoQueuePlaylistTest {
    private val player = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<Context>()).build()

    @After fun release() = player.release()

    private fun item(id: String, url: String = "https://example.test/$id") =
        MediaItem.Builder().setMediaId(id).setUri(url).build()

    private fun ids() = List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId }

    @Test fun `puts the neighbours around the running stream without replacing it`() {
        player.setMediaItem(MediaItem.fromUri("https://example.test/b"))
        player.prepare()
        val transitions = mutableListOf<Int>()
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                transitions += reason
            }
        })

        AutoQueuePlaylist.show(player, listOf(item("a"), item("b"), item("c")), startIndex = 1)

        assertEquals(listOf("a", "b", "c"), ids())
        assertEquals(1, player.currentMediaItemIndex)
        // No transition: still the same playlist entry, its connection is kept.
        assertEquals(emptyList<Int>(), transitions)
    }

    @Test fun `replaces the playlist when another stream is loaded`() {
        player.setMediaItem(MediaItem.fromUri("https://example.test/old"))

        AutoQueuePlaylist.show(player, listOf(item("a"), item("b")), startIndex = 1)

        assertEquals(listOf("a", "b"), ids())
        assertEquals(1, player.currentMediaItemIndex)
    }
}
