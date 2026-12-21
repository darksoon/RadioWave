// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import de.darksoon.radiowave.core.podcast.model.PodcastSearchResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class PodcastDiscoveryTest {

    @get:Rule val tmp = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    private class FakeCharts : PodcastCharts {
        val calls = mutableListOf<Pair<String, PodcastGenre?>>()
        var failWith: Exception? = null
        var failCountry: String? = null
        override suspend fun top(country: String, genre: PodcastGenre?): List<ChartPodcast> {
            calls += country to genre
            if (country == failCountry) throw ChartHttpException(400)
            failWith?.let { throw it }
            return listOf(ChartPodcast(calls.size.toLong(), "Show ${calls.size} $country ${genre?.appleId}"))
        }
        override suspend fun lookup(collectionId: Long, country: String): PodcastSearchResult? = null
    }

    private var now = 1_000_000L
    private val charts = FakeCharts()
    private fun discovery(country: String = "de") =
        PodcastDiscovery(charts, ChartsCache(tmp.root, json), countryProvider = { country }, clock = { now })

    @Test fun `fresh chart comes from the cache`() = runTest {
        val first = discovery().chart(PodcastGenre.COMEDY)
        now += PodcastDiscovery.TTL_MS - 1
        val second = discovery().chart(PodcastGenre.COMEDY)
        assertEquals(first.items, second.items)
        assertEquals(1, charts.calls.size)
        assertEquals("de" to PodcastGenre.COMEDY, charts.calls.single())
    }

    @Test fun `old chart is reloaded, offline shows the old one as stale`() = runTest {
        val first = discovery().chart(null)
        now += PodcastDiscovery.TTL_MS + 1
        charts.failWith = IOException("offline")
        val stale = discovery().chart(null)
        assertTrue(stale.isStale)
        assertEquals(first.items, stale.items)
        assertEquals(first.fetchedAtMs, stale.fetchedAtMs)

        charts.failWith = null
        val fresh = discovery().chart(null)
        assertFalse(fresh.isStale)
        assertEquals(3, charts.calls.size)
    }

    @Test fun `force refresh skips a fresh cache`() = runTest {
        discovery().chart(null)
        discovery().chart(null, forceRefresh = true)
        assertEquals(2, charts.calls.size)
    }

    @Test fun `nothing cached and offline throws`() = runTest {
        charts.failWith = IOException("offline")
        try {
            discovery().chart(PodcastGenre.NEWS)
            fail("expected IOException")
        } catch (expected: IOException) {
        }
    }

    @Test fun `countries and genres are cached separately`() = runTest {
        discovery("de").chart(PodcastGenre.NEWS)
        discovery("at").chart(PodcastGenre.NEWS)
        discovery("de").chart(PodcastGenre.SPORTS)
        discovery("de").chart(PodcastGenre.NEWS)
        assertEquals(3, charts.calls.size)
    }

    @Test fun `unknown storefront falls back to the us charts`() = runTest {
        charts.failCountry = "aq"
        val result = discovery("aq").chart(null)
        assertEquals(listOf("aq" to null, "us" to null), charts.calls)
        assertEquals(1, result.items.size)
    }
}
