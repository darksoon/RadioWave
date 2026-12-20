// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.data

import de.darksoon.radiowave.core.podcast.db.EpisodeEntity
import de.darksoon.radiowave.core.podcast.feed.ParsedEpisode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeMergerTest {

    private fun parsed(guid: String, url: String = "https://x/$guid.mp3", title: String = guid) = ParsedEpisode(
        guid = guid, title = title, description = null, audioUrl = url, mimeType = "audio/mpeg",
        publishedAtMs = 1L, durationMs = 1000L, artworkUrl = null,
    )

    private fun stored(id: Long, guid: String, url: String = "https://x/$guid.mp3", title: String = guid) = EpisodeEntity(
        id = id, podcastId = 7, guid = guid, title = title, audioUrl = url, mimeType = "audio/mpeg",
        publishedAtMs = 1L, durationMs = 1000L,
    )

    @Test fun `new episodes are inserted, known ones keep their id`() {
        val result = EpisodeMerger.merge(
            podcastId = 7,
            existing = listOf(stored(1, "a"), stored(2, "b")),
            parsed = listOf(parsed("c"), parsed("b", title = "b (edited)"), parsed("a")),
        )
        assertEquals(listOf("c"), result.inserts.map { it.guid })
        assertEquals(7L, result.inserts.single().podcastId)
        // "a" is unchanged and therefore not written again
        assertEquals(listOf(2L), result.updates.map { it.id })
        assertEquals("b (edited)", result.updates.single().title)
    }

    @Test fun `duplicate guids in one feed produce one row`() {
        val result = EpisodeMerger.merge(7, emptyList(), listOf(parsed("a"), parsed("a", url = "https://x/other.mp3")))
        assertEquals(1, result.inserts.size)
        assertEquals("https://x/a.mp3", result.inserts.single().audioUrl)
    }

    @Test fun `changed guid with the same audio url is the same episode`() {
        val result = EpisodeMerger.merge(
            podcastId = 7,
            existing = listOf(stored(1, "old-guid", url = "https://x/ep.mp3")),
            parsed = listOf(parsed("new-guid", url = "https://x/ep.mp3", title = "Renamed")),
        )
        assertTrue(result.inserts.isEmpty())
        assertEquals(1L, result.updates.single().id)
        // the stored key stays, so the unique index never clashes
        assertEquals("old-guid", result.updates.single().guid)
    }

    @Test fun `episodes missing from the feed are left alone`() {
        val result = EpisodeMerger.merge(7, listOf(stored(1, "gone")), listOf(parsed("new")))
        assertEquals(listOf("new"), result.inserts.map { it.guid })
        assertTrue(result.updates.isEmpty())
    }

    @Test fun `two live episodes sharing one audio url stay separate`() {
        // Some hosts reuse a placeholder file for several episodes; both guids are still in
        // the feed, so the new one must not overwrite the stored one.
        val result = EpisodeMerger.merge(
            podcastId = 7,
            existing = listOf(stored(1, "a", url = "https://x/shared.mp3")),
            parsed = listOf(parsed("b", url = "https://x/shared.mp3"), parsed("a", url = "https://x/shared.mp3")),
        )
        assertEquals(listOf("b"), result.inserts.map { it.guid })
        assertTrue(result.updates.isEmpty())
    }
}
