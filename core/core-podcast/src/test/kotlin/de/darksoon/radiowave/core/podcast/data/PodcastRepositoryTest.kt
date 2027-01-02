// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.data

import android.content.Context
import android.database.SQLException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.podcast.TestResources
import de.darksoon.radiowave.core.podcast.db.PodcastDatabase
import de.darksoon.radiowave.core.podcast.feed.FeedFetchResult
import de.darksoon.radiowave.core.podcast.feed.FeedFetcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PodcastRepositoryTest {

    private class FakeFetcher : FeedFetcher {
        val responses = ArrayDeque<FeedFetchResult>()
        // Per-URL answers for parallel fetches (OPML import), where the order is not fixed.
        val byUrl = mutableMapOf<String, FeedFetchResult>()
        val requests = mutableListOf<Triple<String, String?, String?>>()
        /** What the user does while the next feed loads. */
        var whileLoading: (suspend () -> Unit)? = null
        override suspend fun fetch(url: String, etag: String?, lastModified: String?): FeedFetchResult {
            requests += Triple(url, etag, lastModified)
            whileLoading?.let { whileLoading = null; it() }
            return byUrl.remove(url) ?: responses.removeFirstOrNull() ?: FeedFetchResult.NetworkError(IOException("no response queued"))
        }
    }

    private lateinit var db: PodcastDatabase
    private val fetcher = FakeFetcher()
    private lateinit var repository: PodcastRepository

    private fun success(resource: String, url: String, moved: Boolean = false, etag: String? = null) =
        FeedFetchResult.Success(TestResources.bytes(resource), url, moved, etag, null)

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), PodcastDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = PodcastRepository(db.podcastDao(), fetcher, clock = { 1_000L })
    }

    @After fun tearDown() = db.close()

    @Test fun `subscribe stores podcast and episodes, second subscribe is detected`() = runTest {
        fetcher.responses += success("feeds/standard.xml", "https://example.com/feed.xml", etag = "\"v1\"")
        val result = repository.subscribe("example.com/feed.xml") as SubscribeResult.Subscribed

        val podcast = repository.observePodcasts().first().single()
        assertEquals(result.podcastId, podcast.id)
        assertEquals("https://example.com/feed.xml", podcast.feedUrl)
        assertEquals("Test & Friends", podcast.title)
        assertEquals(3, podcast.unplayedCount)
        assertEquals(3, repository.observeEpisodes(podcast.id).first().size)

        val again = repository.subscribe("https://example.com/feed.xml")
        assertEquals(SubscribeResult.AlreadySubscribed(podcast.id), again)
        assertEquals(1, fetcher.requests.size)
    }

    @Test fun `refresh deduplicates by guid and keeps listening progress`() = runTest {
        fetcher.responses += success("feeds/standard.xml", "https://example.com/feed.xml", etag = "\"v1\"")
        val id = (repository.subscribe("https://example.com/feed.xml") as SubscribeResult.Subscribed).podcastId
        val before = repository.observeEpisodes(id).first()
        val ep3 = before.first { it.guid == "ep-3" }
        val ep2 = before.first { it.guid == "ep-2" }
        repository.savePosition(ep3.id, positionMs = 120_000L, durationMs = 3_600_000L)
        repository.setPlayed(ep2.id, true)

        fetcher.responses += success("feeds/standard_updated.xml", "https://example.com/feed.xml", etag = "\"v2\"")
        assertNull(repository.refresh(id))
        // the stored validators were sent
        assertEquals("\"v1\"", fetcher.requests.last().second)

        val after = repository.observeEpisodes(id).first()
        // ep-4 is new; ep-2 changed its guid but kept its audio URL: no duplicate
        assertEquals(listOf("ep-4", "ep-3", "ep-2", "ep-1"), after.map { it.guid })
        val ep3After = after.first { it.guid == "ep-3" }
        assertEquals(ep3.id, ep3After.id)
        assertEquals("Episode 3: Seconds (fixed title)", ep3After.title)
        assertEquals(120_000L, ep3After.positionMs)
        assertTrue(after.first { it.guid == "ep-2" }.played)
        assertFalse(after.first { it.guid == "ep-4" }.played)

        // a second identical refresh adds nothing
        fetcher.responses += success("feeds/standard_updated.xml", "https://example.com/feed.xml", etag = "\"v2\"")
        assertNull(repository.refresh(id))
        assertEquals(4, repository.observeEpisodes(id).first().size)
    }

    @Test fun `unfollowing while the feed loads leaves nothing behind`() = runTest {
        fetcher.responses += success("feeds/standard.xml", "https://example.com/feed.xml")
        val id = (repository.subscribe("https://example.com/feed.xml") as SubscribeResult.Subscribed).podcastId

        fetcher.responses += success("feeds/standard_updated.xml", "https://example.com/feed.xml")
        fetcher.whileLoading = { repository.unsubscribe(id) }
        assertNull(repository.refresh(id))
        assertTrue(repository.observePodcasts().first().isEmpty())
        assertTrue(repository.observeEpisodes(id).first().isEmpty())
    }

    @Test fun `auto-download switched on while the feed loads stays on`() = runTest {
        fetcher.responses += success("feeds/standard.xml", "https://example.com/feed.xml")
        val id = (repository.subscribe("https://example.com/feed.xml") as SubscribeResult.Subscribed).podcastId

        fetcher.responses += success("feeds/standard_updated.xml", "https://example.com/feed.xml")
        fetcher.whileLoading = { db.podcastDao().setAutoDownload(id, true) }
        assertNull(repository.refresh(id))
        assertTrue(repository.getPodcast(id)!!.autoDownload)

        fetcher.responses += FeedFetchResult.NotModified("https://example.com/feed.xml", permanentlyMoved = false)
        fetcher.whileLoading = { db.podcastDao().setAutoDownload(id, false) }
        assertNull(repository.refresh(id))
        assertFalse(repository.getPodcast(id)!!.autoDownload)
    }

    @Test fun `not modified keeps episodes, permanent redirect updates the feed url`() = runTest {
        fetcher.responses += success("feeds/standard.xml", "https://example.com/feed.xml")
        val id = (repository.subscribe("https://example.com/feed.xml") as SubscribeResult.Subscribed).podcastId

        fetcher.responses += FeedFetchResult.NotModified("https://example.com/feed.xml", permanentlyMoved = false)
        assertNull(repository.refresh(id))
        assertEquals(3, repository.observeEpisodes(id).first().size)

        fetcher.responses += success("feeds/standard.xml", "https://cdn.example.com/new-feed.xml", moved = true)
        assertNull(repository.refresh(id))
        assertEquals("https://cdn.example.com/new-feed.xml", repository.getPodcast(id)?.feedUrl)
    }

    @Test fun `itunes new-feed-url is followed on subscribe`() = runTest {
        fetcher.responses += success("feeds/messy.xml", "https://old.example.com/feed.xml")
        val id = (repository.subscribe("https://old.example.com/feed.xml") as SubscribeResult.Subscribed).podcastId
        assertEquals("https://new.example.com/feed.rss", repository.getPodcast(id)?.feedUrl)
        assertEquals(4, repository.observeEpisodes(id).first().size)
    }

    @Test fun `failures are reported`() = runTest {
        assertEquals(SubscribeResult.Failed(FeedError.INVALID_URL), repository.subscribe("not a url"))

        fetcher.responses += FeedFetchResult.HttpError(404)
        assertEquals(SubscribeResult.Failed(FeedError.HTTP, 404), repository.subscribe("https://example.com/404"))

        fetcher.responses += success("feeds/not_a_feed.html", "https://example.com/page")
        assertEquals(SubscribeResult.Failed(FeedError.NOT_A_FEED), repository.subscribe("https://example.com/page"))

        assertTrue(repository.observePodcasts().first().isEmpty())
    }

    @Test fun `near the end counts as played, unsubscribe removes everything`() = runTest {
        fetcher.responses += success("feeds/standard.xml", "https://example.com/feed.xml")
        val id = (repository.subscribe("https://example.com/feed.xml") as SubscribeResult.Subscribed).podcastId
        val episode = repository.observeEpisodes(id).first().first()

        repository.savePosition(episode.id, positionMs = 3_590_000L, durationMs = 3_600_000L)
        val saved = repository.getEpisode(episode.id)!!
        assertTrue(saved.played)
        assertEquals(0L, saved.positionMs)
        assertEquals(2, repository.observePodcasts().first().single().unplayedCount)

        repository.unsubscribe(id)
        assertTrue(repository.observePodcasts().first().isEmpty())
        assertNull(repository.getEpisode(episode.id))
    }

    @Test fun `a short episode counts as played only towards its end`() = runTest {
        fetcher.responses += success("feeds/standard.xml", "https://example.com/feed.xml")
        val id = (repository.subscribe("https://example.com/feed.xml") as SubscribeResult.Subscribed).podcastId
        val episode = repository.observeEpisodes(id).first().first()

        repository.savePosition(episode.id, positionMs = 0L, durationMs = 20_000L)
        assertFalse(repository.getEpisode(episode.id)!!.played)
        repository.savePosition(episode.id, positionMs = 5_000L, durationMs = 20_000L)
        val early = repository.getEpisode(episode.id)!!
        assertFalse(early.played)
        assertEquals(5_000L, early.positionMs)
        repository.savePosition(episode.id, positionMs = 20_000L, durationMs = 20_000L)
        assertTrue(repository.getEpisode(episode.id)!!.played)
    }

    @Test fun `opml import subscribes to every feed`() = runTest {
        fetcher.byUrl["https://example.com/daily.xml"] = success("feeds/standard.xml", "https://example.com/daily.xml")
        fetcher.byUrl["http://tech.example.org/rss"] = FeedFetchResult.NetworkError(IOException("offline"))
        val result = repository.importOpml(TestResources.bytes("opml/subscriptions.opml"))
        assertEquals(OpmlImportResult(added = 1, alreadySubscribed = 0, failed = 1), result)
        assertTrue(repository.exportOpml().contains("xmlUrl=\"https://example.com/daily.xml\""))
    }

    @Test fun `https feeds are never moved to plain http`() = runTest {
        fetcher.responses += success("feeds/standard.xml", "http://example.com/feed.xml", moved = true)
        val id = (repository.subscribe("https://example.com/feed.xml") as SubscribeResult.Subscribed).podcastId
        assertEquals("https://example.com/feed.xml", repository.getPodcast(id)?.feedUrl)

        fetcher.responses += success("feeds/standard.xml", "http://cdn.example.com/feed.xml", moved = true)
        assertNull(repository.refresh(id))
        assertEquals("https://example.com/feed.xml", repository.getPodcast(id)?.feedUrl)
        assertTrue(PodcastRepository.isSchemeDowngrade("https://a/feed", "http://a/feed"))
        assertFalse(PodcastRepository.isSchemeDowngrade("http://a/feed", "https://a/feed"))
    }

    @Test fun `refresh reports only newly found episodes, a failing listener doesn't break it`() = runTest {
        val reported = mutableListOf<Pair<Long, List<Long>>>()
        var fail = false
        val repo = PodcastRepository(db.podcastDao(), fetcher, clock = { 1_000L }, newEpisodesListener = { podcastId, ids ->
            reported += podcastId to ids
            if (fail) error("listener broke")
        })
        fetcher.responses += success("feeds/standard.xml", "https://example.com/feed.xml", etag = "\"v1\"")
        val id = (repo.subscribe("https://example.com/feed.xml") as SubscribeResult.Subscribed).podcastId
        assertTrue("subscribing is not a refresh", reported.isEmpty())

        fetcher.responses += success("feeds/standard_updated.xml", "https://example.com/feed.xml", etag = "\"v2\"")
        assertNull(repo.refresh(id))
        val ep4 = repo.observeEpisodes(id).first().first { it.guid == "ep-4" }
        assertEquals(listOf(id to listOf(ep4.id)), reported)

        fail = true
        fetcher.responses += success("feeds/standard_updated.xml", "https://example.com/feed.xml", etag = "\"v3\"")
        assertNull(repo.refresh(id))
        assertEquals("nothing new, nothing reported", 1, reported.size)
    }

    @Test fun `episodes that could not be stored leave the old validators`() = runTest {
        fetcher.responses += success("feeds/standard.xml", "https://example.com/feed.xml", etag = "\"v1\"")
        val id = (repository.subscribe("https://example.com/feed.xml") as SubscribeResult.Subscribed).podcastId

        breakEpisodeInserts()
        fetcher.responses += success("feeds/standard_updated.xml", "https://example.com/feed.xml", etag = "\"v2\"")
        assertThrows(SQLException::class.java) { runBlocking { repository.refresh(id) } }
        assertEquals("\"v1\"", db.podcastDao().getPodcast(id)?.etag)

        repairEpisodeInserts()
        fetcher.responses += success("feeds/standard_updated.xml", "https://example.com/feed.xml", etag = "\"v2\"")
        assertNull(repository.refresh(id))
        assertEquals("asked with what is really stored", "\"v1\"", fetcher.requests.last().second)
        assertTrue(repository.observeEpisodes(id).first().any { it.guid == "ep-4" })
        assertEquals("\"v2\"", db.podcastDao().getPodcast(id)?.etag)
    }

    @Test fun `no subscription without its episodes`() = runTest {
        breakEpisodeInserts()
        fetcher.responses += success("feeds/standard.xml", "https://example.com/feed.xml", etag = "\"v1\"")
        assertTrue(repository.subscribe("https://example.com/feed.xml") is SubscribeResult.Failed)
        assertTrue(repository.getPodcasts().isEmpty())
    }

    private fun breakEpisodeInserts() = db.openHelper.writableDatabase.execSQL(
        "CREATE TRIGGER broken BEFORE INSERT ON episodes BEGIN SELECT RAISE(ABORT, 'broken'); END",
    )

    private fun repairEpisodeInserts() = db.openHelper.writableDatabase.execSQL("DROP TRIGGER broken")

    @Test fun `episodes carry chapters and the download state`() = runTest {
        fetcher.responses += success("feeds/chapters.xml", "https://example.com/chapters.xml")
        val id = (repository.subscribe("https://example.com/chapters.xml") as SubscribeResult.Subscribed).podcastId
        val episodes = repository.observeEpisodes(id).first()
        val psc = episodes.first { it.guid == "psc-1" }
        assertEquals(4, psc.chapters.size)
        assertEquals("Intro", psc.chapters.first().title)
        assertEquals("https://example.com/chapters/p20.json", episodes.first { it.guid == "p20-1" }.chaptersUrl)
        assertEquals(de.darksoon.radiowave.core.podcast.model.EpisodeDownload.NONE, psc.download)
        assertTrue(repository.getInProgressEpisodes(10).isEmpty())

        repository.savePosition(psc.id, 5_000L, null)
        assertEquals(listOf(psc.id), repository.getInProgressEpisodes(10).map { it.id })
        assertEquals(3, repository.getLatestEpisodes(id, 10).size)
        assertEquals(listOf(id), repository.getPodcasts().map { it.id })
    }

    @Test fun `Home gets started episodes and only the latest new one of a podcast`() = runTest {
        fetcher.responses += success("feeds/standard.xml", "https://example.com/feed.xml")
        val id = (repository.subscribe("https://example.com/feed.xml") as SubscribeResult.Subscribed).podcastId
        val all = repository.observeEpisodes(id).first() // newest first
        val requests = fetcher.requests.size

        val new = repository.observeNewEpisodes(sinceMs = 0L, limit = 10).first().single()
        assertEquals(all.first().id, new.id)
        assertEquals("Test & Friends", new.podcastTitle)
        val published = all.first().publishedAtMs!!
        assertTrue("too old", repository.observeNewEpisodes(sinceMs = published + 1, limit = 10).first().isEmpty())
        assertTrue(repository.observeStartedEpisodes(sinceMs = 0L, limit = 10).first().isEmpty())

        // Started (the test clock says 1000): no longer new, and no older episode takes its place.
        repository.savePosition(new.id, positionMs = 120_000L, durationMs = 3_600_000L)
        assertTrue(repository.observeNewEpisodes(sinceMs = 0L, limit = 10).first().isEmpty())
        val started = repository.observeStartedEpisodes(sinceMs = 1_000L, limit = 10).first().single()
        assertEquals(new.id, started.id)
        assertEquals(120_000L, started.positionMs)
        assertTrue(repository.observeStartedEpisodes(sinceMs = 1_001L, limit = 10).first().isEmpty())

        repository.setPlayed(new.id, true)
        assertTrue(repository.observeStartedEpisodes(sinceMs = 0L, limit = 10).first().isEmpty())
        assertTrue(repository.observeNewEpisodes(sinceMs = 0L, limit = 10).first().isEmpty())
        assertEquals("nothing was loaded", requests, fetcher.requests.size)
    }
}
