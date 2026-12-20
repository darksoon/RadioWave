// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.preload

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class PreloadedRedirectsTest {

    private var now = 0L
    private val redirects = PreloadedRedirects(ttlMs = 1_000, maxEntries = 2, nowMs = { now })

    private val server = MockWebServer()

    @Before fun setUp() = server.start()
    @After fun tearDown() = server.shutdown()

    @Test
    fun `an entry is used once`() {
        redirects.put("https://a.example/stream", "https://edge.example/stream")
        assertEquals("https://edge.example/stream", redirects.take("https://a.example/stream"))
        assertNull(redirects.take("https://a.example/stream"))
    }

    @Test
    fun `entries expire`() {
        redirects.put("https://a.example/stream", "https://edge.example/stream")
        now = 1_000
        assertNull(redirects.take("https://a.example/stream"))
    }

    @Test
    fun `only the newest entries are kept`() {
        redirects.put("https://a.example/1", "https://edge.example/1")
        redirects.put("https://a.example/2", "https://edge.example/2")
        redirects.put("https://a.example/3", "https://edge.example/3")
        assertEquals(2, redirects.size())
        assertNull(redirects.take("https://a.example/1"))
        assertEquals("https://edge.example/3", redirects.take("https://a.example/3"))
    }

    @Test
    fun `clear drops everything, invalid and self redirects are ignored`() {
        redirects.put("https://a.example/1", "https://edge.example/1")
        redirects.put("not a url", "https://edge.example/x")
        redirects.put("https://a.example/same", "https://a.example/same")
        assertEquals(1, redirects.size())
        redirects.clear()
        assertEquals(0, redirects.size())
    }

    @Test
    fun `a preparation started before clear cannot store its result`() {
        val startedIn = redirects.generation()
        redirects.clear()
        assertFalse(redirects.put("https://a.example/1", "https://edge.example/1", startedInGeneration = startedIn))
        assertNull(redirects.take("https://a.example/1"))

        val current = redirects.generation()
        assertTrue(redirects.put("https://a.example/1", "https://edge.example/1", startedInGeneration = current))
        assertEquals("https://edge.example/1", redirects.take("https://a.example/1"))
    }

    private fun client() = OkHttpClient.Builder().addInterceptor(redirects).build()

    private fun get(url: String): Pair<Int, String> =
        client().newCall(Request.Builder().url(url).header("Icy-MetaData", "1").build()).execute().use {
            it.code to it.body.string()
        }

    @Test
    fun `the player's request goes straight to the known target, with its headers`() {
        server.enqueue(MockResponse().setBody("edge"))
        redirects.put(server.url("/station").toString(), server.url("/edge").toString())

        assertEquals(200 to "edge", get(server.url("/station").toString()))
        val request = server.takeRequest()
        assertEquals("/edge", request.path)
        assertEquals("1", request.getHeader("Icy-MetaData"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a failing target falls back to the original URL`() {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setBody("original"))
        redirects.put(server.url("/station").toString(), server.url("/gone").toString())

        assertEquals(200 to "original", get(server.url("/station").toString()))
        assertEquals("/gone", server.takeRequest().path)
        assertEquals("/station", server.takeRequest().path)
    }

    @Test
    fun `an unreachable target falls back to the original URL`() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(MockResponse().setBody("original"))
        redirects.put(server.url("/station").toString(), server.url("/dead").toString())

        assertEquals(200 to "original", get(server.url("/station").toString()))
    }

    @Test
    fun `without an entry nothing changes`() {
        server.enqueue(MockResponse().setBody("original"))
        assertEquals(200 to "original", get(server.url("/station").toString()))
        assertEquals("/station", server.takeRequest().path)
    }
}
