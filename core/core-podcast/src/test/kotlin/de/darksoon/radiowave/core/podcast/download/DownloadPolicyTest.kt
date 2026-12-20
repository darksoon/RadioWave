// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import androidx.work.NetworkType
import de.darksoon.radiowave.core.podcast.download.DownloadPolicy.Connection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadPolicyTest {

    @Test fun `wifi only by default, mobile data when allowed`() {
        assertEquals(NetworkType.UNMETERED, DownloadPolicy.requiredNetworkType(allowMobileData = false))
        assertEquals(NetworkType.CONNECTED, DownloadPolicy.requiredNetworkType(allowMobileData = true))
    }

    @Test fun `connection matrix`() {
        assertTrue(DownloadPolicy.mayDownloadOn(Connection.UNMETERED, allowMobileData = false))
        assertTrue(DownloadPolicy.mayDownloadOn(Connection.UNMETERED, allowMobileData = true))
        assertFalse(DownloadPolicy.mayDownloadOn(Connection.METERED, allowMobileData = false))
        assertTrue(DownloadPolicy.mayDownloadOn(Connection.METERED, allowMobileData = true))
        assertFalse(DownloadPolicy.mayDownloadOn(Connection.NONE, allowMobileData = true))
        assertFalse(DownloadPolicy.mayDownloadOn(Connection.NONE, allowMobileData = false))
    }

    @Test fun `only single http files can be downloaded`() {
        assertTrue(DownloadPolicy.isDownloadable("https://cdn.example.com/a.mp3", "audio/mpeg"))
        assertTrue(DownloadPolicy.isDownloadable("HTTP://cdn.example.com/a.m4a?x=1", null))
        assertFalse(DownloadPolicy.isDownloadable("file:///sdcard/a.mp3", "audio/mpeg"))
        assertFalse(DownloadPolicy.isDownloadable("content://x/y", null))
        assertFalse(DownloadPolicy.isDownloadable("ftp://example.com/a.mp3", null))
        assertFalse(DownloadPolicy.isDownloadable("https://example.com/live/index.m3u8?token=1", null))
        assertFalse(DownloadPolicy.isDownloadable("https://example.com/live", "application/x-mpegURL"))
        assertFalse(DownloadPolicy.isDownloadable("https://example.com/live", "application/vnd.apple.mpegurl"))
    }

    @Test fun `free space keeps a reserve`() {
        val reserve = DownloadPolicy.FREE_SPACE_RESERVE_BYTES
        assertTrue(DownloadPolicy.hasRoomFor(100, reserve + 100))
        assertFalse(DownloadPolicy.hasRoomFor(101, reserve + 100))
        assertTrue(DownloadPolicy.hasRoomFor(null, reserve + 1))
        assertFalse(DownloadPolicy.hasRoomFor(null, reserve))
    }

    @Test fun `only network errors are retried, a limited number of times`() {
        assertTrue(DownloadPolicy.shouldRetry(DownloadError.NETWORK, attempt = 0))
        assertFalse(DownloadPolicy.shouldRetry(DownloadError.NETWORK, attempt = DownloadPolicy.MAX_ATTEMPTS - 1))
        DownloadError.entries.filter { it != DownloadError.NETWORK }.forEach {
            assertFalse(DownloadPolicy.shouldRetry(it, attempt = 0))
        }
    }

    @Test fun `stored error names parse back`() {
        DownloadError.entries.forEach { assertEquals(it, DownloadError.parse(it.name)) }
        assertEquals(null, DownloadError.parse("whatever"))
        assertEquals(null, DownloadError.parse(null))
    }
}
