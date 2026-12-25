// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.player

import de.darksoon.radiowave.core.model.RewindSong
import de.darksoon.radiowave.core.model.SongHistoryEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class RecentSongsTest {
    private val minute = 60_000L
    private val base = 100 * minute

    private fun entry(id: Long, artist: String, title: String, atMs: Long) =
        SongHistoryEntry(id, "s", "Radio", "$artist - $title", artist, title, atMs)

    @Test
    fun `without a rewind window the history stays as it is`() {
        val history = listOf(entry(2, "B", "Zweites Lied", base), entry(1, "A", "Erstes Lied", base - minute))

        val merged = mergeRecentSongs(history, emptyList())

        assertEquals(listOf("Zweites Lied", "Erstes Lied"), merged.map { it.title })
        assertEquals(listOf(null, null), merged.map { it.rewindSongId })
    }

    @Test
    fun `songs in the window appear once and can be played`() {
        val history = listOf(
            entry(3, "B", "Zweites Lied", base + minute),
            entry(2, "A", "Erstes Lied", base - 2 * minute),
            entry(1, "A", "Erstes Lied", base - 80 * minute),
        )
        val songs = listOf(
            RewindSong(7L, "Erstes Lied", "A", base),
            RewindSong(9L, "Zweites Lied", "B", base + minute),
        )

        val merged = mergeRecentSongs(history, songs)

        // The play 80 minutes ago is another one.
        assertEquals(listOf(9L, 7L, null), merged.map { it.rewindSongId })
        assertEquals(base - 80 * minute, merged.last().atMs)
    }

    @Test
    fun `offsets are readable`() {
        assertEquals("0:09", formatRewindOffset(9_900L))
        assertEquals("12:34", formatRewindOffset(754_000L))
        assertEquals("1:00:05", formatRewindOffset(3_605_000L))
    }
}
