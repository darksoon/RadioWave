// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.logo

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HomepageLogoLoaderTest {
    private var now = 10_000_000L
    private val file = File(Files.createTempDirectory("logo-loader").toFile(), "logos.tsv")
    private val home = "https://radio.example.org/"
    private val logo = HomepageLogoResolver.Logo("https://radio.example.org/icon.png", ByteArray(4), "image/png")

    private class FakeSource(var outcome: HomepageLogoResolver.Outcome) : HomepageLogoSource {
        var resolves = 0
        var downloads = 0
        var downloadResult: HomepageLogoResolver.Logo? = null

        override suspend fun resolve(homepageUrl: String): HomepageLogoResolver.Outcome {
            resolves++
            return outcome
        }

        override suspend fun downloadImage(imageUrl: String): HomepageLogoResolver.Logo? {
            downloads++
            return downloadResult
        }
    }

    private var enabled = true
    private var network = true

    private fun loader(source: HomepageLogoSource) = HomepageLogoLoader(
        source = source,
        cache = HomepageLogoCache(file, clock = { now }),
        isEnabled = { enabled },
        isNetworkAllowed = { network },
        clock = { now },
        flushScope = null, // write through, deterministic
    )

    @Test
    fun switchedOffOrNoNetworkMeansNoRequest() = runBlocking {
        val source = FakeSource(HomepageLogoResolver.Outcome.Found(logo))
        enabled = false
        assertNull(loader(source).load(home, null))
        enabled = true
        network = false
        assertNull(loader(source).load(home, null))
        assertEquals(0, source.resolves)
    }

    @Test
    fun fromCacheOnlyNeverContactsAnyone() = runBlocking {
        val source = FakeSource(HomepageLogoResolver.Outcome.Found(logo))
        assertNull(loader(source).load(home, null, allowNetwork = false))
        assertEquals(0, source.resolves)

        // Known address, but the picture is not stored: still no download.
        assertNotNull(loader(source).load(home, null))
        source.downloadResult = logo
        assertNull(loader(source).load(home, null, allowNetwork = false))
        assertEquals(0, source.downloads)
    }

    @Test
    fun unreachableIsRetriedOnlyAfterShortTtl() = runBlocking {
        val source = FakeSource(HomepageLogoResolver.Outcome.Unreachable)
        val loader = loader(source)
        assertNull(loader.load(home, null))
        now += HomepageLogoLoader.UNREACHABLE_RETRY_MS - 1
        assertNull(loader.load(home, null))
        assertEquals(1, source.resolves)

        now += 2
        source.outcome = HomepageLogoResolver.Outcome.Found(logo)
        assertNotNull(loader.load(home, null))
        assertEquals(2, source.resolves)
        // Unreachable is never written to the file.
        assertFalse(file.readText().contains("\t-"))
    }

    @Test
    fun nothingUsableIsPersistedAndNotAskedAgain() = runBlocking {
        val source = FakeSource(HomepageLogoResolver.Outcome.NothingUsable)
        assertNull(loader(source).load(home, null))
        // A fresh loader (app restart) reads the result from the file.
        assertNull(loader(source).load(home, null))
        assertEquals(1, source.resolves)
    }

    @Test
    fun foundImageIsDownloadedAgainFromRememberedUrlAndDroppedWhenGone() = runBlocking {
        val source = FakeSource(HomepageLogoResolver.Outcome.Found(logo))
        assertNotNull(loader(source).load(home, null))
        assertEquals(1, source.resolves)

        // No disk cache here: the remembered image URL is fetched directly, no page reload.
        source.downloadResult = logo
        assertNotNull(loader(source).load(home, null))
        assertEquals(1, source.resolves)
        assertEquals(1, source.downloads)

        // Image vanished: resolve the homepage again.
        source.downloadResult = null
        source.outcome = HomepageLogoResolver.Outcome.NothingUsable
        assertNull(loader(source).load(home, null))
        assertEquals(2, source.resolves)
    }

    @Test
    fun clearAllForgetsResults() = runBlocking {
        val source = FakeSource(HomepageLogoResolver.Outcome.NothingUsable)
        val loader = loader(source)
        loader.load(home, null)
        loader.clearAll(diskCache = null, memoryCache = null)
        assertFalse(file.exists())
        loader.load(home, null)
        assertEquals(2, source.resolves)
    }
}
