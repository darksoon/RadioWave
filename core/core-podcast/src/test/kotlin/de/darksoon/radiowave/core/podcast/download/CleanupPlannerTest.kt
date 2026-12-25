// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupPlannerTest {

    private fun download(
        id: Long,
        podcast: Long = 1,
        published: Long? = id,
        completed: Long = id,
        bytes: Long = 100,
        played: Boolean = false,
        position: Long = 0,
        automatic: Boolean = true,
    ) = CleanupCandidate(
        episodeId = id, podcastId = podcast, title = "Episode $id", podcastTitle = "Podcast $podcast",
        publishedAtMs = published, positionMs = position, played = played, bytes = bytes,
        automatic = automatic, completedAtMs = completed, fileName = "$id.mp3", generation = 1,
    )

    private fun plan(rules: CleanupRules, vararg downloads: CleanupCandidate, inUse: Long? = null) =
        CleanupPlanner.plan(downloads.toList(), rules, inUse).associate { it.download.episodeId to it.reason }

    @Test fun `nothing is deleted by default, not even with includeManual alone`() {
        val all = arrayOf(download(1, played = true), download(2, bytes = Long.MAX_VALUE / 4), download(3))
        assertFalse(CleanupRules().isActive)
        assertTrue(plan(CleanupRules(), *all).isEmpty())
        assertTrue(plan(CleanupRules(includeManual = true), *all).isEmpty())
    }

    @Test fun `delete after listening takes only finished automatic downloads`() {
        val downloads = arrayOf(
            download(1, played = true),
            download(2),
            download(3, position = 5_000),
            download(4, played = true, automatic = false),
            download(5, played = true),
        )
        val rules = CleanupRules(deletePlayed = true)
        assertEquals(mapOf(1L to CleanupReason.PLAYED), plan(rules, *downloads, inUse = 5))
        assertEquals(setOf(1L, 4L), plan(rules.copy(includeManual = true), *downloads, inUse = 5).keys)
    }

    @Test fun `keeps the latest episodes of each podcast by publication date`() {
        val downloads = arrayOf(
            download(1, podcast = 1, published = 300),
            download(2, podcast = 1, published = 100),
            download(3, podcast = 1, published = 200),
            download(4, podcast = 2, published = 1),
            download(5, podcast = 1, published = null),
        )
        assertEquals(
            mapOf(2L to CleanupReason.OLDER_EPISODE, 5L to CleanupReason.OLDER_EPISODE),
            plan(CleanupRules(keepPerPodcast = 2), *downloads),
        )
    }

    @Test fun `older episodes that are playing, started or downloaded by hand stay`() {
        val downloads = arrayOf(
            download(9), download(1), download(2, position = 1), download(3, automatic = false), download(4),
        )
        assertEquals(setOf(4L), plan(CleanupRules(keepPerPodcast = 1), *downloads, inUse = 1).keys)
    }

    @Test fun `the storage limit deletes played ones first, then the oldest, and no more than needed`() {
        val downloads = arrayOf(download(1), download(2), download(3, played = true), download(4), download(5))
        assertEquals(setOf(3L), plan(CleanupRules(maxBytes = 400), *downloads).keys)
        assertEquals(setOf(3L, 1L, 2L), plan(CleanupRules(maxBytes = 200), *downloads).keys)
        assertTrue(plan(CleanupRules(maxBytes = 500), *downloads).isEmpty())
    }

    @Test fun `the latest download stays even above the limit`() {
        assertTrue(plan(CleanupRules(maxBytes = 50), download(1, bytes = 900)).isEmpty())
        assertEquals(setOf(1L), plan(CleanupRules(maxBytes = 50), download(1), download(2, bytes = 900)).keys)
    }

    @Test fun `the storage limit never touches protected downloads`() {
        val downloads = arrayOf(
            download(1, automatic = false), download(2, position = 9), download(3), download(4), download(5),
        )
        assertEquals(setOf(4L), plan(CleanupRules(maxBytes = 1), *downloads, inUse = 3).keys)
    }

    @Test fun `planning again after the cleanup removes nothing more`() {
        val rules = CleanupRules(deletePlayed = true, keepPerPodcast = 2, maxBytes = 150, includeManual = true)
        val downloads = (1L..9L).map { download(it, podcast = it % 2, played = it == 9L) }
        val gone = CleanupPlanner.plan(downloads, rules, null).map { it.download }
        assertTrue(gone.isNotEmpty())
        assertTrue(CleanupPlanner.plan(downloads - gone.toSet(), rules, null).isEmpty())
    }

    @Test fun `unknown values mean off`() {
        assertEquals(CleanupRules(), CleanupRules(keepPerPodcast = -1, maxBytes = 1).sanitized())
        assertEquals(CleanupRules(keepPerPodcast = 3), CleanupRules(keepPerPodcast = 3, maxBytes = -5).sanitized())
    }
}
