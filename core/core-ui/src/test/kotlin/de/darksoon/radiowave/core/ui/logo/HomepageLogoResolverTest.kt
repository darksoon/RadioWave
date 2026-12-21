// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.logo

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomepageLogoResolverTest {
    @Test
    fun neverContactsLocalAddresses() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("<head><link rel=icon href=/a.png></head>"))
            val resolver = HomepageLogoResolver(OkHttpClient(), imageSize = { 64 to 64 })
            val outcome = resolver.resolve(server.url("/").toString())
            // Blocked before connecting (localhost name / loopback literal) or by the DNS
            // filter (machine host name resolving to loopback) — either way nothing is fetched.
            assertTrue(outcome !is HomepageLogoResolver.Outcome.Found)
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun rejectsNonHttpHomepages() = runBlocking {
        val resolver = HomepageLogoResolver(OkHttpClient(), imageSize = { 64 to 64 })
        assertEquals(HomepageLogoResolver.Outcome.NothingUsable, resolver.resolve("file:///data/data/x"))
        assertEquals(HomepageLogoResolver.Outcome.NothingUsable, resolver.resolve("not a url"))
    }
}
