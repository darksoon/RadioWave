// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.feed

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OkHttpFeedFetcherTest {

    private val server = MockWebServer()
    private val fetcher = OkHttpFeedFetcher(OkHttpClient(), maxBytes = 1_000)

    @Before fun setUp() = server.start()
    @After fun tearDown() = server.shutdown()

    @Test fun `success returns body and validators`() = runTest {
        server.enqueue(MockResponse().setBody("<rss/>").setHeader("ETag", "\"v1\"").setHeader("Last-Modified", "Wed, 02 Oct 2024 13:00:00 GMT"))
        val result = fetcher.fetch(server.url("/feed").toString()) as FeedFetchResult.Success
        assertArrayEquals("<rss/>".toByteArray(), result.bytes)
        assertEquals("\"v1\"", result.etag)
        assertEquals("Wed, 02 Oct 2024 13:00:00 GMT", result.lastModified)
        assertFalse(result.permanentlyMoved)
        val request = server.takeRequest()
        assertNull(request.getHeader("If-None-Match"))
    }

    @Test fun `conditional request yields not modified`() = runTest {
        server.enqueue(MockResponse().setResponseCode(304))
        val result = fetcher.fetch(server.url("/feed").toString(), etag = "\"v1\"", lastModified = "Wed, 02 Oct 2024 13:00:00 GMT")
        assertTrue(result is FeedFetchResult.NotModified)
        val request = server.takeRequest()
        assertEquals("\"v1\"", request.getHeader("If-None-Match"))
        assertEquals("Wed, 02 Oct 2024 13:00:00 GMT", request.getHeader("If-Modified-Since"))
    }

    @Test fun `permanent redirects are reported with the final url`() = runTest {
        server.enqueue(MockResponse().setResponseCode(301).setHeader("Location", "/moved"))
        server.enqueue(MockResponse().setResponseCode(308).setHeader("Location", "/final"))
        server.enqueue(MockResponse().setBody("<rss/>"))
        val result = fetcher.fetch(server.url("/feed").toString()) as FeedFetchResult.Success
        assertTrue(result.permanentlyMoved)
        assertEquals(server.url("/final").toString(), result.finalUrl)
    }

    @Test fun `a temporary redirect in the chain keeps the old url`() = runTest {
        server.enqueue(MockResponse().setResponseCode(301).setHeader("Location", "/moved"))
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/final"))
        server.enqueue(MockResponse().setBody("<rss/>"))
        val result = fetcher.fetch(server.url("/feed").toString()) as FeedFetchResult.Success
        assertFalse(result.permanentlyMoved)
    }

    @Test fun `http errors and oversized bodies`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        assertEquals(FeedFetchResult.HttpError(404), fetcher.fetch(server.url("/missing").toString()))

        server.enqueue(MockResponse().setBody("x".repeat(2_000)))
        assertEquals(FeedFetchResult.TooLarge, fetcher.fetch(server.url("/big").toString()))
    }

    @Test fun `invalid url is a network error, not a crash`() = runTest {
        assertTrue(fetcher.fetch("not a url") is FeedFetchResult.NetworkError)
    }
}
