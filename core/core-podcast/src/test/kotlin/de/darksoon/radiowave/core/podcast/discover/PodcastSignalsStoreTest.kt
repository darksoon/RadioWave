// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import de.darksoon.radiowave.core.podcast.feed.ParsedFeed
import de.darksoon.radiowave.core.podcast.feed.PodrollItem
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PodcastSignalsStoreTest {

    @get:Rule val tmp = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private fun file() = File(tmp.root, "signals.json")

    private fun feed(categories: List<String> = emptyList(), podroll: List<PodrollItem> = emptyList()) = ParsedFeed(
        title = "T", author = null, description = null, artworkUrl = null, websiteUrl = null, newFeedUrl = null,
        episodes = emptyList(), categories = categories, podroll = podroll,
    )

    @Test fun `feed genres and podroll are stored and survive a restart`() = runTest {
        val store = PodcastSignalsStore(file(), json)
        assertFalse(store.hasMetadata(1))
        store.onFeedParsed(1, feed(listOf("Comedy", "Unknown", "Stand-Up"), listOf(PodrollItem("https://a.example/f"))), newSubscription = true)
        store.rememberAppleEntry(1, appleId = 77, genreId = PodcastGenre.NEWS.appleId)

        val reloaded = PodcastSignalsStore(file(), json).load()[1]!!
        assertEquals(listOf(PodcastGenre.COMEDY.appleId), reloaded.feedGenreIds)
        assertEquals(listOf(PodcastGenre.COMEDY.appleId, PodcastGenre.NEWS.appleId), reloaded.genreIds)
        assertEquals(77L, reloaded.appleId)
        assertEquals(listOf(StoredPodrollItem("https://a.example/f")), reloaded.podroll)
    }

    @Test fun `a feed without tags still counts as read`() = runTest {
        val store = PodcastSignalsStore(file(), json)
        store.onFeedParsed(5, feed(), newSubscription = false)
        assertTrue(store.hasMetadata(5))
    }

    @Test fun `refresh keeps apple data, a new subscription under a reused id does not`() = runTest {
        val store = PodcastSignalsStore(file(), json)
        store.onFeedParsed(1, feed(), newSubscription = true)
        store.rememberAppleEntry(1, appleId = 77, genreId = 1303)
        store.onFeedParsed(1, feed(listOf("History")), newSubscription = false)
        assertEquals(77L, store.load()[1]!!.appleId)
        assertEquals(listOf(1487, 1303), store.load()[1]!!.genreIds)

        store.onFeedParsed(1, feed(), newSubscription = true)
        assertNull(store.load()[1]!!.appleId)
        assertTrue(store.load()[1]!!.genreIds.isEmpty())
    }

    @Test fun `unfollow removes the entry, a broken file reads as empty`() = runTest {
        val store = PodcastSignalsStore(file(), json)
        store.onFeedParsed(1, feed(listOf("News")), newSubscription = true)
        store.onUnsubscribed(1)
        assertFalse(store.hasMetadata(1))

        file().writeText("{not json")
        assertTrue(PodcastSignalsStore(file(), json).load().isEmpty())
    }
}
