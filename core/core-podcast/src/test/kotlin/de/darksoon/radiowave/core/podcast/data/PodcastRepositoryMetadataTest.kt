// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.podcast.TestResources
import de.darksoon.radiowave.core.podcast.db.PodcastDatabase
import de.darksoon.radiowave.core.podcast.feed.FeedFetchResult
import de.darksoon.radiowave.core.podcast.feed.FeedFetcher
import de.darksoon.radiowave.core.podcast.feed.ParsedFeed
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PodcastRepositoryMetadataTest {

    private class RecordingListener : FeedMetadataListener {
        val parsed = mutableListOf<Triple<Long, String, Boolean>>()
        val removed = mutableListOf<Long>()
        var known = true
        override suspend fun onFeedParsed(podcastId: Long, feed: ParsedFeed, newSubscription: Boolean) {
            parsed += Triple(podcastId, feed.title, newSubscription)
        }
        override suspend fun onUnsubscribed(podcastId: Long) {
            removed += podcastId
        }
        override suspend fun hasMetadata(podcastId: Long): Boolean = known
    }

    private class FakeFetcher : FeedFetcher {
        val responses = ArrayDeque<FeedFetchResult>()
        val requests = mutableListOf<Pair<String?, String?>>()
        override suspend fun fetch(url: String, etag: String?, lastModified: String?): FeedFetchResult {
            requests += etag to lastModified
            return responses.removeFirst()
        }
    }

    private lateinit var db: PodcastDatabase
    private val fetcher = FakeFetcher()
    private val listener = RecordingListener()
    private lateinit var repository: PodcastRepository
    private var unmetered = true

    private fun success(etag: String?) = FeedFetchResult.Success(
        TestResources.bytes("feeds/standard.xml"), "https://example.com/feed.xml", false, etag, null,
    )

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), PodcastDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = PodcastRepository(
            db.podcastDao(), fetcher, clock = { 1_000L }, metadataListener = listener, isUnmetered = { unmetered },
        )
    }

    @After fun tearDown() = db.close()

    @Test fun `follow, refresh and unfollow are reported`() = runTest {
        fetcher.responses += success("\"v1\"")
        val id = (repository.subscribe("https://example.com/feed.xml") as SubscribeResult.Subscribed).podcastId
        fetcher.responses += success("\"v2\"")
        assertNull(repository.refresh(id))
        repository.unsubscribe(id)

        assertEquals(listOf(Triple(id, "Test & Friends", true), Triple(id, "Test & Friends", false)), listener.parsed)
        assertEquals(listOf(id), listener.removed)
        // Known metadata: the refresh was conditional.
        assertEquals("\"v1\"", fetcher.requests[1].first)
    }

    @Test fun `missing metadata makes the next refresh unconditional`() = runTest {
        fetcher.responses += success("\"v1\"")
        val id = (repository.subscribe("https://example.com/feed.xml") as SubscribeResult.Subscribed).podcastId
        listener.known = false
        fetcher.responses += success("\"v2\"")
        assertNull(repository.refresh(id))
        assertEquals(null to null, fetcher.requests[1])
    }

    @Test fun `on a metered connection the refresh stays conditional`() = runTest {
        fetcher.responses += success("\"v1\"")
        val id = (repository.subscribe("https://example.com/feed.xml") as SubscribeResult.Subscribed).podcastId
        listener.known = false
        unmetered = false
        fetcher.responses += FeedFetchResult.NotModified("https://example.com/feed.xml", permanentlyMoved = false)
        assertNull(repository.refresh(id))
        assertEquals("\"v1\"", fetcher.requests[1].first)
    }

    @Test fun `a preview stores nothing and following it does not load the feed again`() = runTest {
        fetcher.responses += success("\"v1\"")
        val preview = (repository.loadPreview("example.com/feed.xml") as PreviewResult.Loaded).preview
        assertEquals("Test & Friends", preview.feed.title)
        assertTrue(repository.getPodcasts().isEmpty())

        val result = repository.subscribePreview(preview) as SubscribeResult.Subscribed
        assertEquals(1, fetcher.requests.size)
        assertEquals(3, repository.getLatestEpisodes(result.podcastId, 10).size)
        assertEquals(Triple(result.podcastId, "Test & Friends", true), listener.parsed.single())
        assertEquals(SubscribeResult.AlreadySubscribed(result.podcastId), repository.subscribePreview(preview))
    }

    @Test fun `preview failures are reported`() = runTest {
        assertEquals(PreviewResult.Failed(FeedError.INVALID_URL), repository.loadPreview("not a url"))
        fetcher.responses += FeedFetchResult.HttpError(404)
        assertEquals(PreviewResult.Failed(FeedError.HTTP, 404), repository.loadPreview("https://example.com/x"))
    }
}
