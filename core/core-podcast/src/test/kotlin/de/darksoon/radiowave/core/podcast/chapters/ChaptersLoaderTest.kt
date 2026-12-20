// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.chapters

import de.darksoon.radiowave.core.podcast.model.Chapter
import de.darksoon.radiowave.core.podcast.model.Episode
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ChaptersLoaderTest {

    private val server = MockWebServer()
    private val client = OkHttpClient()

    @Before fun setUp() = server.start()

    @After fun tearDown() = server.shutdown()

    private fun episode(chaptersUrl: String?, chapters: List<Chapter> = emptyList()) = Episode(
        id = 1, podcastId = 1, guid = "g", title = "t", description = null,
        audioUrl = "https://cdn.example.com/a.mp3", mimeType = "audio/mpeg",
        publishedAtMs = null, durationMs = null, artworkUrl = null,
        chapters = chapters, chaptersUrl = chaptersUrl,
    )

    /** The mock server speaks plain http, so the https rule is relaxed to "this server". */
    private fun loader(maxBytes: Long = ChaptersLoader.MAX_BYTES) =
        ChaptersLoader(client, maxBytes) { it.startsWith(server.url("/").toString()) }

    @Test fun `loads and caches the chapters file`() = runTest {
        server.enqueue(MockResponse().setBody("""{"chapters":[{"startTime":5,"title":"Five"}]}"""))
        val url = server.url("/c.json").toString()
        val loader = loader()

        assertEquals(listOf(Chapter(5_000, "Five")), loader.chaptersFor(episode(url)))
        assertEquals(listOf(Chapter(5_000, "Five")), loader.chaptersFor(episode(url)))
        assertEquals(1, server.requestCount)
    }

    @Test fun `feed chapters win and nothing is fetched`() = runTest {
        val own = listOf(Chapter(0, "Feed"))
        assertEquals(own, loader().chaptersFor(episode(server.url("/c.json").toString(), own)))
        assertEquals(0, server.requestCount)
    }

    @Test fun `plain http links are never fetched in production`() = runTest {
        val loader = ChaptersLoader(client)
        assertTrue(loader.chaptersFor(episode(server.url("/c.json").toString())).isEmpty())
        assertEquals(0, server.requestCount)
        assertTrue(ChaptersLoader.isHttps("HTTPS://example.com/c.json"))
        assertFalse(ChaptersLoader.isHttps("http://example.com/c.json"))
    }

    @Test fun `oversized files and errors give no chapters and are retried later`() = runTest {
        val big = """{"chapters":[""" + (1..2000).joinToString(",") { """{"startTime":$it,"title":"Chapter $it"}""" } + "]}"
        server.enqueue(MockResponse().setBody(big))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setBody("""{"chapters":[{"startTime":1,"title":"Ok"}]}"""))
        val url = server.url("/c.json").toString()
        val loader = loader(maxBytes = 4 * 1024)

        assertTrue(loader.chaptersFor(episode(url)).isEmpty())
        assertTrue(loader.chaptersFor(episode(url)).isEmpty())
        assertEquals(listOf(Chapter(1_000, "Ok")), loader.chaptersFor(episode(url)))
    }

    @Test fun `redirect away from an allowed address is refused`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(302).setHeader("Location", "http://127.0.0.1:1/elsewhere.json"),
        )
        val loader = ChaptersLoader(client, isAllowedUrl = { it == server.url("/c.json").toString() })
        assertTrue(loader.chaptersFor(episode(server.url("/c.json").toString())).isEmpty())
    }
}
