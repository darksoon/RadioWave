// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import de.darksoon.radiowave.core.podcast.TestResources
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

// The header parser runs on the platform XmlPullParser.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PodrollPreviewLoaderTest {

    @get:Rule val tmp = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val server = MockWebServer()

    @Before fun setUp() = server.start()

    @After fun tearDown() = server.shutdown()

    @Test fun `previews come from the feed header and are cached, failures too`() = runTest {
        var now = 0L
        val file = File(tmp.root, "podroll.json")
        val good = server.url("/good.xml").toString()
        val broken = server.url("/broken.xml").toString()
        // A long feed: only the beginning is needed.
        val padding = "<item><title>x</title></item>".repeat(20_000)
        val body = String(TestResources.bytes("feeds/podroll.xml"), Charsets.UTF_8).replace("</channel>", "$padding</channel>")
        server.enqueue(MockResponse().setBody(Buffer().writeUtf8(body)))
        server.enqueue(MockResponse().setBody("not xml at all"))

        val loader = PodrollPreviewLoader(OkHttpClient(), file, json).also { it.clockForTest { now } }
        val first = loader.load(listOf(good, broken))
        assertEquals(listOf(PodrollPreview(good, "Recommender Show", "Rec Host", "https://rec.example.com/cover.jpg")), first)
        assertEquals(2, server.requestCount)

        // Within a day neither the good nor the failed feed is asked again, also after a restart.
        now += 60 * 60 * 1000L
        val again = PodrollPreviewLoader(OkHttpClient(), file, json).also { it.clockForTest { now } }.load(listOf(good, broken))
        assertEquals(first, again)
        assertEquals(2, server.requestCount)
    }
}
