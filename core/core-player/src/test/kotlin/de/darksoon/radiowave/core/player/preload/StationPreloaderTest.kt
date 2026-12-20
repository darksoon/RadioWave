// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.preload

import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class StationPreloaderTest {

    private val server = MockWebServer()
    private val redirects = PreloadedRedirects(ttlMs = 60_000, maxEntries = 4, nowMs = { 0L })
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build()
    private val resolvedFor = mutableListOf<Pair<String, Boolean>>()
    private var now = 0L

    private fun preloader(resolve: (Station, Boolean) -> Station = { station, _ -> station }) =
        StationPreloader(
            resolveStream = { station, automotive ->
                resolvedFor += station.uuid to automotive
                resolve(station, automotive)
            },
            redirects = redirects,
            clientProvider = { client },
            nowMs = { now },
        )

    private fun station(id: String, path: String = "/$id") =
        Station(uuid = id, name = id, streamUrl = server.url(path).toString())

    @Before fun setUp() = server.start()
    @After fun tearDown() = server.shutdown()

    private fun redirect(to: String) = MockResponse().setResponseCode(302).setHeader("Location", to)

    @Test
    fun `follows a redirect chain and remembers the stream address`() = runBlocking<Unit> {
        server.enqueue(redirect("/hop"))
        server.enqueue(redirect("/edge"))
        server.enqueue(MockResponse().setBody("audio"))

        assertEquals(server.url("/edge").toString(), preloader().finalUrl(server.url("/station").toString()))
        assertEquals(listOf("/station", "/hop", "/edge"), List(3) { server.takeRequest().path })
    }

    @Test
    fun `a direct stream has nothing to shorten and is not requested again`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody("audio"))
        val preloader = preloader()

        assertNull(preloader.finalUrl(server.url("/direct").toString()))
        assertNull(preloader.finalUrl(server.url("/direct").toString()))
        // The second round only refreshed DNS — no second stream request.
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `a refresh re-checks the redirect but skips the known stream`() = runBlocking<Unit> {
        server.enqueue(redirect("/edge"))
        server.enqueue(MockResponse().setBody("audio"))
        server.enqueue(redirect("/edge"))
        val preloader = preloader()

        assertEquals(server.url("/edge").toString(), preloader.finalUrl(server.url("/station").toString()))
        assertEquals(server.url("/edge").toString(), preloader.finalUrl(server.url("/station").toString()))
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `a new edge server is followed to the end`() = runBlocking<Unit> {
        server.enqueue(redirect("/edge1"))
        server.enqueue(MockResponse().setBody("audio"))
        server.enqueue(redirect("/edge2"))
        server.enqueue(MockResponse().setBody("audio"))
        val preloader = preloader()

        preloader.finalUrl(server.url("/station").toString())
        assertEquals(server.url("/edge2").toString(), preloader.finalUrl(server.url("/station").toString()))
    }

    @Test
    fun `errors and unusable URLs prepare nothing`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(302))
        val preloader = preloader()

        assertNull(preloader.finalUrl(server.url("/broken").toString()))
        assertNull(preloader.finalUrl(server.url("/no-location").toString()))
        assertNull(preloader.finalUrl("file:///sdcard/x.mp3"))
        assertNull(preloader.finalUrl("not a url"))
    }

    @Test
    fun `too many redirects prepare nothing`() = runBlocking<Unit> {
        repeat(10) { server.enqueue(redirect("/loop")) }
        assertNull(preloader().finalUrl(server.url("/loop").toString()))
        assertTrue(server.requestCount <= 6)
    }

    @Test
    fun `warm up stores the targets for the player`() = runBlocking<Unit> {
        server.enqueue(redirect("/edge-a"))
        server.enqueue(MockResponse().setBody("audio"))
        server.enqueue(MockResponse().setBody("audio")) // b: direct stream

        preloader().warmUp(listOf(station("a"), station("b")))

        assertEquals(server.url("/edge-a").toString(), redirects.take(server.url("/a").toString()))
        assertNull(redirects.take(server.url("/b").toString()))
    }

    @Test
    fun `warm up resolves the stream for phone and car and prepares both when they differ`() = runBlocking<Unit> {
        server.enqueue(redirect("/edge-hq"))
        server.enqueue(MockResponse().setBody("audio"))
        server.enqueue(redirect("/edge-car"))
        server.enqueue(MockResponse().setBody("audio"))
        val preloader = preloader { station, automotive ->
            station.copy(streamUrl = server.url(if (automotive) "/car" else "/hq").toString())
        }

        preloader.warmUp(listOf(station("a")))

        assertEquals(listOf("a" to false, "a" to true), resolvedFor)
        assertEquals(server.url("/edge-hq").toString(), redirects.take(server.url("/hq").toString()))
        assertEquals(server.url("/edge-car").toString(), redirects.take(server.url("/car").toString()))
    }

    @Test
    fun `at most two stations are prepared`() = runBlocking<Unit> {
        repeat(3) { server.enqueue(MockResponse().setBody("audio")) }
        preloader().warmUp(listOf(station("a"), station("b"), station("c")))
        assertEquals(listOf("a", "a", "b", "b"), resolvedFor.map { it.first })
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `a failing stream lookup still prepares the station's own URL`() = runBlocking<Unit> {
        server.enqueue(redirect("/edge"))
        server.enqueue(MockResponse().setBody("audio"))
        val preloader = preloader { _, _ -> error("directory down") }

        preloader.warmUp(listOf(station("a")))

        assertEquals(server.url("/edge").toString(), redirects.take(server.url("/a").toString()))
    }

    @Test
    fun `clear drops what was prepared`() = runBlocking<Unit> {
        server.enqueue(redirect("/edge"))
        server.enqueue(MockResponse().setBody("audio"))
        val preloader = preloader()
        preloader.warmUp(listOf(station("a")))
        preloader.clear()
        assertNull(redirects.take(server.url("/a").toString()))
    }

    @Test
    fun `a direct stream is requested again after an hour`() = runBlocking<Unit> {
        repeat(2) { server.enqueue(MockResponse().setBody("audio")) }
        val preloader = preloader()

        assertNull(preloader.finalUrl(server.url("/direct").toString()))
        now += StationPreloader.ROUTE_RECHECK_MS - 1
        assertNull(preloader.finalUrl(server.url("/direct").toString()))
        assertEquals(1, server.requestCount)

        now += 1
        assertNull(preloader.finalUrl(server.url("/direct").toString()))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `a result that arrives after clear is thrown away`() = runBlocking<Unit> {
        server.enqueue(redirect("/edge").setHeadersDelay(400, TimeUnit.MILLISECONDS))
        server.enqueue(MockResponse().setBody("audio"))
        val preloader = preloader()

        val job = launch(Dispatchers.Default) { preloader.warmUp(listOf(station("a"))) }
        delay(100)
        preloader.clear() // e.g. the phone just switched to mobile data
        job.join()

        assertEquals(0, redirects.size())
        assertNull(redirects.take(server.url("/a").toString()))
    }

    @Test
    fun `cancelling aborts a hanging request at once`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody("audio").setHeadersDelay(5, TimeUnit.SECONDS))
        val preloader = preloader()

        val job = launch(Dispatchers.Default) { preloader.warmUp(listOf(station("a"))) }
        delay(200)
        val started = System.nanoTime()
        job.cancelAndJoin()
        val tookMs = (System.nanoTime() - started) / 1_000_000

        assertTrue("cancel took $tookMs ms", tookMs < 2_000)
        assertEquals(0, redirects.size())
    }
}
