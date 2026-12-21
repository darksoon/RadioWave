// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.logo

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomepageLogoResolverTest {
    private val server = MockWebServer()
    private val paths = mutableListOf<String>()

    private var started = false

    @After
    fun tearDown() {
        if (started) server.shutdown()
    }

    /** Serves [routes] (path → response) and allows exactly this local server, nothing else private. */
    private fun resolverFor(
        routes: Map<String, () -> MockResponse>,
        imageSize: (ByteArray) -> Pair<Int, Int>? = { 64 to 64 },
    ): HomepageLogoResolver {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                synchronized(paths) { paths += path }
                return routes[path]?.invoke() ?: MockResponse().setResponseCode(404)
            }
        }
        server.start()
        started = true
        val port = server.port
        return HomepageLogoResolver(
            baseClient = OkHttpClient(),
            imageSize = imageSize,
            isAllowedUrl = { url: HttpUrl -> url.port == port || PublicAddressPolicy.isAllowedUrl(url) },
            publicNetworkOnly = false,
        )
    }

    private fun html(body: String) = MockResponse().setHeader("Content-Type", "text/html").setBody(body)

    private fun png(size: Int = 200) =
        MockResponse().setHeader("Content-Type", "image/png").setBody(Buffer().write(ByteArray(size)))

    @Test
    fun neverContactsLocalAddressesWithTheRealPolicy() = runBlocking {
        server.start()
        started = true
        server.enqueue(html("<head><link rel=icon href=/a.png></head>"))
        val resolver = HomepageLogoResolver(OkHttpClient(), imageSize = { 64 to 64 })
        val outcome = resolver.resolve(server.url("/").toString())
        // Blocked before connecting (localhost name / loopback literal) or by the DNS
        // filter (machine host name resolving to loopback) — either way nothing is fetched.
        assertTrue(outcome !is HomepageLogoResolver.Outcome.Found)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun rejectsNonHttpHomepages() = runBlocking {
        val resolver = HomepageLogoResolver(OkHttpClient(), imageSize = { 64 to 64 })
        assertEquals(HomepageLogoResolver.Outcome.NothingUsable, resolver.resolve("file:///data/data/x"))
        assertEquals(HomepageLogoResolver.Outcome.NothingUsable, resolver.resolve("not a url"))
    }

    @Test
    fun findsIconFromPage() = runBlocking {
        val resolver = resolverFor(
            mapOf(
                "/" to { html("<head><link rel=apple-touch-icon href=/touch.png></head>") },
                "/touch.png" to { png() },
            ),
            imageSize = { 180 to 180 },
        )
        val outcome = resolver.resolve(server.url("/").toString())
        assertTrue(outcome is HomepageLogoResolver.Outcome.Found)
        assertEquals(server.url("/touch.png").toString(), (outcome as HomepageLogoResolver.Outcome.Found).logo.imageUrl)
    }

    @Test
    fun redirectsToPrivateHostsAreNotFollowed() = runBlocking {
        val resolver = resolverFor(
            mapOf(
                "/" to { html("<head><link rel=icon href=/a.png><link rel=apple-touch-icon href=/b.png></head>") },
                "/a.png" to { MockResponse().setResponseCode(302).setHeader("Location", "http://192.168.1.1/a.png") },
                "/b.png" to { MockResponse().setResponseCode(301).setHeader("Location", "http://[fd00::1]/b.png") },
                "/favicon.ico" to { MockResponse().setResponseCode(302).setHeader("Location", "http://localhost:1/x.ico") },
            ),
        )
        val outcome = resolver.resolve(server.url("/").toString())
        assertEquals(HomepageLogoResolver.Outcome.NothingUsable, outcome)
        // Only the local test server was asked; the private targets never got a request.
        assertEquals(listOf("/", "/b.png", "/a.png", "/favicon.ico"), synchronized(paths) { paths.toList() })
    }

    @Test
    fun tooManyRedirectsGiveUp() = runBlocking {
        val resolver = resolverFor(
            mapOf(
                "/" to { MockResponse().setResponseCode(302).setHeader("Location", "/1") },
                "/1" to { MockResponse().setResponseCode(302).setHeader("Location", "/2") },
                "/2" to { MockResponse().setResponseCode(302).setHeader("Location", "/3") },
                "/3" to { MockResponse().setResponseCode(302).setHeader("Location", "/4") },
                "/4" to { html("<head><link rel=icon href=/a.png></head>") },
                "/a.png" to { png() },
            ),
        )
        assertTrue(resolver.resolve(server.url("/").toString()) !is HomepageLogoResolver.Outcome.Found)
        assertFalse(synchronized(paths) { "/4" in paths })
    }

    @Test
    fun imageLimitsAreEnforced() = runBlocking {
        // Too many bytes, not an image type, SVG, and too large in pixels: nothing usable.
        val resolver = resolverFor(
            mapOf(
                "/" to {
                    html(
                        "<head><link rel=icon sizes=512x512 href=/big.png>" +
                            "<link rel=icon sizes=256x256 href=/text.png>" +
                            "<link rel=icon sizes=192x192 href=/vector.png>" +
                            "<link rel=icon sizes=128x128 href=/huge.png></head>",
                    )
                },
                "/big.png" to { png(size = (HomepageLogoResolver.MAX_IMAGE_BYTES + 1).toInt()) },
                "/text.png" to { MockResponse().setHeader("Content-Type", "text/plain").setBody("x") },
                "/vector.png" to { MockResponse().setHeader("Content-Type", "image/svg+xml").setBody("<svg/>") },
                "/huge.png" to { png(size = 16) },
            ),
            imageSize = { bytes -> if (bytes.size == 16) 4096 to 4096 else 64 to 64 },
        )
        assertEquals(HomepageLogoResolver.Outcome.NothingUsable, resolver.resolve(server.url("/").toString()))
    }

    @Test
    fun oversizedHtmlIsCutNotRejected() = runBlocking {
        val head = "<head><link rel=icon href=/a.png></head>"
        val resolver = resolverFor(
            mapOf(
                "/" to { html(head + " ".repeat(2 * HomepageLogoResolver.MAX_HTML_BYTES.toInt())) },
                "/a.png" to { png() },
            ),
        )
        assertTrue(resolver.resolve(server.url("/").toString()) is HomepageLogoResolver.Outcome.Found)
    }

    @Test
    fun redirectTargetsMustStayOnTheHomepageDomain() {
        val home = setOf(HomepageLogoResolver.registrableDomain("https://www.radio-example.de/".toHttpUrl())!!)
        assertEquals(setOf("radio-example.de"), home)
        fun allowed(from: String, to: String) =
            HomepageLogoResolver.redirectTargetAllowed(from.toHttpUrl(), to.toHttpUrl(), home)
        assertTrue(allowed("https://www.radio-example.de/a.png", "https://cdn.radio-example.de/a.png"))
        assertTrue(allowed("https://img.other.net/a.png", "https://img.other.net/b.png"))
        assertFalse(allowed("https://www.radio-example.de/a.png", "https://tracker.example.com/a.png"))
        assertFalse(allowed("https://img.other.net/a.png", "https://evil.org/a.png"))
    }
}
