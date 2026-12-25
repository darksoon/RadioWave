// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.update

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class GitHubReleasesTest {
    private val server = MockWebServer()

    @Before fun start() = server.start()

    @After fun stop() = server.shutdown()

    private fun release(
        tag: String = "\"v1.0.25\"",
        prerelease: Boolean = false,
        draft: Boolean = false,
        asset: String = "RadioWave-v1.0.25.apk",
        notes: String = "",
    ) = """{"tag_name":$tag,"draft":$draft,"prerelease":$prerelease,"body":"$notes","assets":[{"name":"$asset"}]}"""

    private suspend fun latest(response: MockResponse): String? {
        server.enqueue(response)
        return GitHubReleases(OkHttpClient(), server.url("/latest").toString()).latest()?.toString()
    }

    private fun ok(body: String) = MockResponse().setBody(body)

    @Test fun `reads the version of the latest release`() = runTest {
        assertEquals("1.0.25", latest(ok(release())))
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("RadioWave/1.0", request.getHeader("User-Agent"))
        assertNull(request.getHeader("Cookie"))
    }

    @Test fun `no pre-releases, drafts or releases without an app file`() {
        assertNull(GitHubReleases.parse(release(prerelease = true)))
        assertNull(GitHubReleases.parse(release(draft = true)))
        assertNull(GitHubReleases.parse(release(tag = "\"v1.0.25-rc1\"")))
        assertNull(GitHubReleases.parse(release(asset = "RadioWave-v1.0.25.aab")))
    }

    @Test fun `unusable answers are no version`() {
        listOf("", "<html>", "[]", "null", "{}", release(tag = "7"), release(tag = "null"), release(tag = "{}"))
            .forEach { assertNull(it, GitHubReleases.parse(it)) }
    }

    @Test fun `errors and too large answers are no version`() = runTest {
        assertNull(latest(MockResponse().setResponseCode(403).setBody(release())))
        assertNull(latest(MockResponse().setResponseCode(500)))
        assertNull(latest(ok(release(notes = "x".repeat(GitHubReleases.MAX_ANSWER_BYTES.toInt())))))
    }

    @Test fun `does not follow an answer to another address`() = runTest {
        val moved = MockResponse().setResponseCode(302).addHeader("Location", server.url("/other").toString())
        assertNull(latest(moved))
        assertEquals(1, server.requestCount)
    }
}
