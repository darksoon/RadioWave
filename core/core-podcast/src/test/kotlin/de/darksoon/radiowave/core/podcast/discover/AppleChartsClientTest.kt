// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import de.darksoon.radiowave.core.podcast.TestResources
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class AppleChartsClientTest {

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val server = MockWebServer()
    private lateinit var client: AppleChartsClient

    private fun resource(path: String) = String(TestResources.bytes(path), Charsets.UTF_8)

    @Before fun setUp() {
        server.start()
        client = AppleChartsClient(OkHttpClient(), json, marketingBaseUrl = server.url("/m/"), itunesBaseUrl = server.url("/i/"))
    }

    @After fun tearDown() = server.shutdown()

    @Test fun `overall chart uses the marketing feed with country only`() = runTest {
        server.enqueue(MockResponse().setBody(resource("charts/marketing.json")))
        val items = client.top("DE", genre = null)
        assertEquals(3, items.size)
        val request = server.takeRequest()
        assertEquals("/m/api/v2/de/podcasts/top/50/podcasts.json", request.requestUrl!!.encodedPath)
        assertNull(request.requestUrl!!.query)
    }

    @Test fun `overall chart falls back to the classic feed`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setBody(resource("charts/legacy.json")))
        assertEquals(2, client.top("de", genre = null).size)
        server.takeRequest()
        assertEquals("/i/de/rss/toppodcasts/limit=50/json", server.takeRequest().requestUrl!!.encodedPath)
    }

    @Test fun `genre chart sends country and genre id only`() = runTest {
        server.enqueue(MockResponse().setBody(resource("charts/legacy.json")))
        val items = client.top("at", PodcastGenre.TRUE_CRIME)
        assertEquals(listOf(1488, 1488), items.map { it.genreId })
        val request = server.takeRequest()
        assertEquals("/i/at/rss/toppodcasts/limit=50/genre=1488/json", request.requestUrl!!.encodedPath)
        assertNull(request.requestUrl!!.query)
    }

    @Test fun `http error of a genre chart is reported with its code`() = runTest {
        server.enqueue(MockResponse().setResponseCode(400))
        try {
            client.top("zz", PodcastGenre.NEWS)
            throw AssertionError("expected ChartHttpException")
        } catch (e: ChartHttpException) {
            assertEquals(400, e.code)
        }
    }

    @Test fun `lookup resolves the feed and the top-level genre`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"resultCount":1,"results":[{"collectionId":42,"collectionName":"Show","artistName":"Host",
                "feedUrl":"https://feeds.example.com/show","primaryGenreName":"Politik","genreIds":["1527","26","1489"]}]}""",
            ),
        )
        val result = client.lookup(42, "de")!!
        assertEquals("https://feeds.example.com/show", result.feedUrl)
        assertEquals(1489, result.appleGenreId)
        val url = server.takeRequest().requestUrl!!
        assertEquals("/i/lookup", url.encodedPath)
        assertEquals("42", url.queryParameter("id"))
        assertEquals("de", url.queryParameter("country"))
    }
}
