// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.search

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

class ITunesPodcastSearchTest {

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    private val body = """
        {"resultCount":4,"results":[
          {"collectionId":1,"collectionName":"Show A","artistName":"Ann","feedUrl":"https://a.example/feed","artworkUrl600":"https://img/a600.jpg","artworkUrl100":"https://img/a100.jpg","primaryGenreName":"News","unknown":1},
          {"collectionId":2,"collectionName":"No feed","artistName":"Bob"},
          {"collectionId":3,"collectionName":"Show A again","feedUrl":"https://a.example/feed"},
          {"collectionId":4,"collectionName":"Unsafe","feedUrl":"file:///x"}
        ]}
    """.trimIndent()

    @Test fun `results without usable feed url are dropped`() {
        val results = ITunesPodcastSearch(OkHttpClient(), json).parse(body)
        assertEquals(1, results.size)
        val a = results.single()
        assertEquals("Show A", a.title)
        assertEquals("Ann", a.author)
        assertEquals("https://a.example/feed", a.feedUrl)
        assertEquals("https://img/a600.jpg", a.artworkUrl)
        assertEquals("News", a.genre)
    }

    @Test fun `request uses the podcast entity without any key`() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody(body))
        server.start()
        try {
            val search = ITunesPodcastSearch(OkHttpClient(), json, baseUrl = server.url("/"))
            assertEquals(1, search.search("  test & more ").size)
            val url = server.takeRequest().requestUrl!!
            assertEquals("/search", url.encodedPath)
            assertEquals("podcast", url.queryParameter("media"))
            assertEquals("podcast", url.queryParameter("entity"))
            assertEquals("test & more", url.queryParameter("term"))
        } finally {
            server.shutdown()
        }
    }
}
