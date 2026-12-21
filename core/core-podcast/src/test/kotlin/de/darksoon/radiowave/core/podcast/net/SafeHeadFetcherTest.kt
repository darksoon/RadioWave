// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.net

import kotlinx.coroutines.test.runTest
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class SafeHeadFetcherTest {

    private val server = MockWebServer()

    @Before fun setUp() = server.start()

    @After fun tearDown() = server.shutdown()

    /** The local test server is allowed except for paths under /blocked. */
    private fun fetcher() = SafeHeadFetcher(
        OkHttpClient(),
        urlPolicy = { url -> url.host == server.hostName && !url.encodedPath.startsWith("/blocked") },
        dns = Dns.SYSTEM,
    )

    private fun redirect(to: String) = MockResponse().setResponseCode(302).setHeader("Location", to)

    @Test fun `reads at most the requested bytes`() = runTest {
        server.enqueue(MockResponse().setBody("x".repeat(10_000)))
        val bytes = fetcher().fetch(server.url("/feed").toString(), maxBytes = 100, accept = "*/*")
        assertEquals(100, bytes!!.size)
    }

    @Test fun `follows up to three redirects, each one checked`() = runTest {
        server.enqueue(redirect("/a"))
        server.enqueue(redirect("/b"))
        server.enqueue(redirect("/c"))
        server.enqueue(MockResponse().setBody("ok"))
        assertArrayEquals("ok".toByteArray(), fetcher().fetch(server.url("/start").toString(), 100, "*/*"))
        assertEquals(4, server.requestCount)
    }

    @Test fun `a fourth redirect is refused`() = runTest {
        repeat(4) { server.enqueue(redirect("/next$it")) }
        server.enqueue(MockResponse().setBody("too far"))
        assertNull(fetcher().fetch(server.url("/start").toString(), 100, "*/*"))
        assertEquals(4, server.requestCount)
    }

    @Test fun `a redirect to a forbidden target is not followed`() = runTest {
        server.enqueue(redirect("/blocked/feed"))
        assertNull(fetcher().fetch(server.url("/start").toString(), 100, "*/*"))
        assertEquals(1, server.requestCount)
    }

    @Test fun `default policy refuses plain http and local hosts before connecting`() = runTest {
        val strict = SafeHeadFetcher(OkHttpClient())
        assertNull(strict.fetch(server.url("/feed").toString(), 100, "*/*"))
        assertNull(strict.fetch("https://localhost/feed", 100, "*/*"))
        assertEquals(0, server.requestCount)
    }
}
