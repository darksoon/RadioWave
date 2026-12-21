// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.logo

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomepageLogoCacheTest {
    private var now = 1_000_000L
    private val dir: File = Files.createTempDirectory("logo-cache").toFile()
    private val file = File(dir, "logos.tsv")

    private fun cache(maxEntries: Int = 100) = HomepageLogoCache(
        file = file,
        clock = { now },
        successTtlMs = 1_000,
        failureTtlMs = 100,
        maxEntries = maxEntries,
    )

    @Test
    fun remembersResultsAcrossInstancesUntilTtlExpires() {
        val first = cache()
        first.putFound("https://a.example/", "https://a.example/icon.png")
        first.putNothingUsable("https://b.example/")
        first.flush()

        val reloaded = cache()
        assertEquals(HomepageLogoCache.Lookup.Found("https://a.example/icon.png"), reloaded.lookup("https://a.example/"))
        assertEquals(HomepageLogoCache.Lookup.NothingUsable, reloaded.lookup("https://b.example/"))
        assertEquals(HomepageLogoCache.Lookup.Unknown, reloaded.lookup("https://c.example/"))

        now += 101 // failure TTL over, success still valid
        assertEquals(HomepageLogoCache.Lookup.Unknown, reloaded.lookup("https://b.example/"))
        assertEquals(HomepageLogoCache.Lookup.Found("https://a.example/icon.png"), reloaded.lookup("https://a.example/"))

        now += 1_000
        assertEquals(HomepageLogoCache.Lookup.Unknown, reloaded.lookup("https://a.example/"))
    }

    @Test
    fun clockGoingBackwardsExpiresEntries() {
        val cache = cache()
        cache.putFound("https://a.example/", "https://a.example/icon.png")
        now -= 10
        assertEquals(HomepageLogoCache.Lookup.Unknown, cache.lookup("https://a.example/"))
    }

    @Test
    fun evictsOldestBeyondLimitAndSupportsRemove() {
        val cache = cache(maxEntries = 2)
        cache.putNothingUsable("k1"); now++
        cache.putNothingUsable("k2"); now++
        cache.putNothingUsable("k3")
        cache.flush()
        assertEquals(HomepageLogoCache.Lookup.Unknown, cache.lookup("k1"))
        assertEquals(HomepageLogoCache.Lookup.NothingUsable, cache().lookup("k3"))
        cache.remove("k3")
        cache.flush()
        assertEquals(HomepageLogoCache.Lookup.Unknown, cache().lookup("k3"))
    }

    @Test
    fun writesOnlyOnFlushAndClearDeletesEverything() {
        val cache = cache()
        cache.putFound("https://a.example/", "https://a.example/icon.png")
        cache.putNothingUsable("https://b.example/")
        assertFalse(file.exists())
        cache.flush()
        assertTrue(file.exists())
        assertEquals(listOf("https://a.example/icon.png"), cache.foundImageUrls())

        cache.clear()
        assertFalse(file.exists())
        assertEquals(HomepageLogoCache.Lookup.Unknown, cache.lookup("https://a.example/"))
        assertEquals(HomepageLogoCache.Lookup.Unknown, cache().lookup("https://b.example/"))
    }

    @Test
    fun ignoresValuesThatWouldBreakTheFileFormatAndCorruptLines() {
        val cache = cache()
        cache.putFound("https://a.example/", "https://a.example/x\tinjected")
        assertEquals(HomepageLogoCache.Lookup.Unknown, cache.lookup("https://a.example/"))

        file.appendText("garbage line\nnot-a-number\tk\t-\n")
        assertEquals(HomepageLogoCache.Lookup.Unknown, cache().lookup("k"))
    }
}
