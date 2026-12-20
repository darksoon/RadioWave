// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EpisodeDownloaderTest {

    @get:Rule val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private val bytes = ByteArray(200_000) { (it % 251).toByte() }
    private val plenty = { Long.MAX_VALUE / 2 }
    private val progress = mutableListOf<Triple<Long, Long?, String?>>()
    private val listener: suspend (Long, Long?, String?) -> Unit = { d, t, v -> progress += Triple(d, t, v) }
    private lateinit var part: File

    @Before fun setUp() {
        server.start()
        part = File(tmp.root, "1.part")
    }

    @After fun tearDown() = server.shutdown()

    private fun downloader(maxBytes: Long = DownloadPolicy.MAX_FILE_BYTES) = EpisodeDownloader(OkHttpClient(), maxBytes = maxBytes)
    private fun url() = server.url("/ep.mp3").toString()
    private fun audio(body: ByteArray) = MockResponse().setBody(Buffer().write(body)).setHeader("Content-Type", "audio/mpeg")

    @Test fun `downloads the whole file and reports the validator`() = runTest {
        server.enqueue(audio(bytes).setHeader("ETag", "\"abc\""))
        val result = downloader().download(url(), part, validator = null, expectedTotal = null, usableSpace = plenty, listener = listener)
        assertEquals(EpisodeDownloader.Result.Success(bytes.size.toLong()), result)
        assertArrayEquals(bytes, part.readBytes())
        assertEquals(Triple(bytes.size.toLong(), bytes.size.toLong(), "\"abc\""), progress.last())
        assertEquals("identity", server.takeRequest().getHeader("Accept-Encoding"))
    }

    @Test fun `continues a partial file with a range request`() = runTest {
        part.writeBytes(bytes.copyOfRange(0, 50_000))
        server.enqueue(
            audio(bytes.copyOfRange(50_000, bytes.size))
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 50000-199999/200000"),
        )
        val result = downloader().download(url(), part, validator = "\"abc\"", expectedTotal = null, usableSpace = plenty, listener = listener)
        assertEquals(EpisodeDownloader.Result.Success(200_000), result)
        assertArrayEquals(bytes, part.readBytes())
        val request = server.takeRequest()
        assertEquals("bytes=50000-", request.getHeader("Range"))
        assertEquals("\"abc\"", request.getHeader("If-Range"))
    }

    @Test fun `a changed file (200 instead of 206) is downloaded again from the start`() = runTest {
        part.writeBytes(ByteArray(1_000) { 9 })
        server.enqueue(audio(bytes))
        val result = downloader().download(url(), part, validator = "\"old\"", expectedTotal = null, usableSpace = plenty, listener = listener)
        assertEquals(EpisodeDownloader.Result.Success(bytes.size.toLong()), result)
        assertArrayEquals(bytes, part.readBytes())
    }

    @Test fun `without validator and known size a partial file is not trusted`() = runTest {
        part.writeBytes(ByteArray(1_000) { 9 })
        server.enqueue(audio(bytes))
        downloader().download(url(), part, validator = null, expectedTotal = null, usableSpace = plenty, listener = listener)
        assertNull(server.takeRequest().getHeader("Range"))
        assertArrayEquals(bytes, part.readBytes())
    }

    @Test fun `an unexpected range is never mixed into the file`() = runTest {
        part.writeBytes(bytes.copyOfRange(0, 50_000))
        server.enqueue(audio(ByteArray(10)).setResponseCode(206).setHeader("Content-Range", "bytes 10-19/200000"))
        val result = downloader().download(url(), part, validator = "\"abc\"", expectedTotal = null, usableSpace = plenty, listener = listener)
        assertEquals(DownloadError.NETWORK, (result as EpisodeDownloader.Result.Failed).error)
        assertFalse(part.exists())
    }

    @Test fun `server errors`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setBody("<html>Paywall</html>").setHeader("Content-Type", "text/html; charset=utf-8"))
        server.enqueue(MockResponse().setResponseCode(416))
        val d = downloader()
        fun Any.error() = (this as EpisodeDownloader.Result.Failed).error
        assertEquals(DownloadError.HTTP, d.download(url(), part, null, null, plenty, listener).error())
        assertEquals(DownloadError.NETWORK, d.download(url(), part, null, null, plenty, listener).error())
        assertEquals(DownloadError.NETWORK, d.download(url(), part, null, null, plenty, listener).error())
        assertEquals(DownloadError.NOT_AUDIO, d.download(url(), part, null, null, plenty, listener).error())
        part.writeBytes(ByteArray(5))
        assertEquals(DownloadError.NETWORK, d.download(url(), part, "\"v\"", null, plenty, listener).error())
        assertFalse("416 drops the stale part", part.exists())
    }

    @Test fun `size limits`() = runTest {
        // Announced too large.
        server.enqueue(audio(bytes))
        assertEquals(
            DownloadError.TOO_LARGE,
            (downloader(maxBytes = 1_000).download(url(), part, null, null, plenty, listener) as EpisodeDownloader.Result.Failed).error,
        )
        // No length announced (chunked), grows past the limit.
        server.enqueue(audio(bytes).setChunkedBody(Buffer().write(bytes), 4_096))
        assertEquals(
            DownloadError.TOO_LARGE,
            (downloader(maxBytes = 50_000).download(url(), part, null, null, plenty, listener) as EpisodeDownloader.Result.Failed).error,
        )
        assertFalse(part.exists())
    }

    @Test fun `not enough free space`() = runTest {
        server.enqueue(audio(bytes))
        val result = downloader().download(url(), part, null, null, usableSpace = { DownloadPolicy.FREE_SPACE_RESERVE_BYTES }, listener = listener)
        assertEquals(DownloadError.NO_SPACE, (result as EpisodeDownloader.Result.Failed).error)
    }

    @Test fun `unreachable server is a network error`() = runTest {
        val result = downloader().download("http://127.0.0.1:1/ep.mp3", part, null, null, plenty, listener)
        assertEquals(DownloadError.NETWORK, (result as EpisodeDownloader.Result.Failed).error)
    }

    @Test fun `header helpers`() {
        assertEquals(100L, EpisodeDownloader.rangeStart("bytes 100-999/1000"))
        assertEquals(1000L, EpisodeDownloader.totalFromContentRange("bytes 100-999/1000"))
        assertNull(EpisodeDownloader.totalFromContentRange("bytes 100-999/*"))
        assertNull(EpisodeDownloader.rangeStart(null))
    }

    @Test fun `without validator a part is continued when the total size still matches`() = runTest {
        part.writeBytes(bytes.copyOfRange(0, 50_000))
        server.enqueue(
            audio(bytes.copyOfRange(50_000, bytes.size))
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 50000-199999/200000"),
        )
        val result = downloader().download(url(), part, validator = null, expectedTotal = 200_000, usableSpace = plenty, listener = listener)
        assertEquals(EpisodeDownloader.Result.Success(200_000), result)
        assertArrayEquals(bytes, part.readBytes())
        val request = server.takeRequest()
        assertEquals("bytes=50000-", request.getHeader("Range"))
        assertNull(request.getHeader("If-Range"))
    }

    @Test fun `without validator a changed total size means a different file`() = runTest {
        part.writeBytes(bytes.copyOfRange(0, 50_000))
        server.enqueue(audio(ByteArray(10)).setResponseCode(206).setHeader("Content-Range", "bytes 50000-50009/300000"))
        val result = downloader().download(url(), part, validator = null, expectedTotal = 200_000, usableSpace = plenty, listener = listener)
        assertEquals(DownloadError.NETWORK, (result as EpisodeDownloader.Result.Failed).error)
        assertFalse("the stale part is dropped, the next run starts at zero", part.exists())
    }

    @Test fun `with validator a different total size is not mixed in either`() = runTest {
        part.writeBytes(bytes.copyOfRange(0, 50_000))
        server.enqueue(audio(ByteArray(10)).setResponseCode(206).setHeader("Content-Range", "bytes 50000-50009/999999"))
        val result = downloader().download(url(), part, validator = "\"abc\"", expectedTotal = 200_000, usableSpace = plenty, listener = listener)
        assertEquals(DownloadError.NETWORK, (result as EpisodeDownloader.Result.Failed).error)
        assertFalse(part.exists())
    }

    @Test fun `only audio-like content types are saved`() {
        listOf(null, "", "audio/mpeg", "Audio/MP4; charset=binary", "audio/x-m4a", "video/mp4", "application/octet-stream", "application/ogg", "binary/octet-stream")
            .forEach { assertTrue("$it", EpisodeDownloader.isAcceptedContentType(it)) }
        listOf("text/html; charset=utf-8", "application/json", "image/jpeg", "text/plain", "application/xhtml+xml", "video/webm", "application/x-mpegurl")
            .forEach { assertFalse("$it", EpisodeDownloader.isAcceptedContentType(it)) }
    }

    @Test fun `json error pages are not saved as audio`() = runTest {
        server.enqueue(MockResponse().setBody("{\"error\":\"expired\"}").setHeader("Content-Type", "application/json"))
        val result = downloader().download(url(), part, null, null, plenty, listener)
        assertEquals(DownloadError.NOT_AUDIO, (result as EpisodeDownloader.Result.Failed).error)
    }
}
