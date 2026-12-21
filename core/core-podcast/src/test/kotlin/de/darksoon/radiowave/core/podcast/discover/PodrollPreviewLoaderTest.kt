// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import de.darksoon.radiowave.core.podcast.TestResources
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

// The header parser runs on the platform XmlPullParser.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PodrollPreviewLoaderTest {

    @get:Rule val tmp = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private var now = 1_000_000_000L
    private val feed = TestResources.bytes("feeds/podroll.xml")

    private fun store() = JsonFileStore(
        File(tmp.root, "podroll.json"),
        MapSerializer(String.serializer(), CachedPreview.serializer()),
        json,
    )

    private fun TestScope.loader(source: FeedHeadSource) =
        PodrollPreviewLoader(source, store(), clock = { now }, io = StandardTestDispatcher(testScheduler))

    private val good = "https://good.example/feed.xml"
    private val broken = "https://broken.example/feed.xml"

    @Test fun `previews arrive one by one, failures are cached with backoff`() = runTest {
        val calls = mutableListOf<String>()
        val source = FeedHeadSource { url ->
            calls += url
            if (url == good) feed else "not xml".toByteArray()
        }
        val emissions = loader(source).previews(listOf(good, broken), allowNetwork = true).toList()
        assertEquals(emptyList<PodrollPreview>(), emissions.first())
        val preview = emissions.last().single()
        assertEquals(PodrollPreview(good, "Recommender Show", "Rec Host", "https://rec.example.com/cover.jpg"), preview)
        assertEquals(2, calls.size)

        // A new loader (app restart) within a day: both answered from the file, nothing fetched.
        now += 60 * 60 * 1000L
        val cached = loader(source).previews(listOf(good, broken), allowNetwork = true).toList()
        assertEquals(listOf(preview), cached.last())
        assertEquals(2, calls.size)

        // After a day the failed feed is tried again, the good one is still fresh.
        now += PodrollPreviewLoader.FAILURE_BASE_MS
        loader(source).previews(listOf(good, broken), allowNetwork = true).toList()
        assertEquals(listOf(good, broken, broken), calls)
    }

    @Test fun `the failure is recorded before the parse, so a crash is not retried at once`() = runTest {
        val source = FeedHeadSource { throw StackOverflowError("hostile feed") }
        val result = loader(source).previews(listOf(broken), allowNetwork = true).toList()
        assertTrue(result.last().isEmpty())
        val entry = store().read()!![broken]!!
        assertEquals(1, entry.failures)
        assertFalse(PodrollPreviewLoader.isDue(entry, now + 1))
    }

    @Test fun `without network only cached previews show`() = runTest {
        val calls = AtomicInteger()
        val result = loader { calls.incrementAndGet(); feed }.previews(listOf(good), allowNetwork = false).toList()
        assertEquals(listOf(emptyList<PodrollPreview>()), result)
        assertEquals(0, calls.get())
    }

    @Test fun `at most four feeds load at the same time`() = runTest {
        val running = AtomicInteger()
        var peak = 0
        val release = CompletableDeferred<Unit>()
        val source = FeedHeadSource {
            peak = maxOf(peak, running.incrementAndGet())
            release.await()
            running.decrementAndGet()
            feed
        }
        val urls = (1..10).map { "https://f$it.example/feed.xml" }
        val job = launch { loader(source).previews(urls, allowNetwork = true).toList() }
        testScheduler.advanceUntilIdle()
        assertEquals(PodrollPreviewLoader.PARALLEL, peak)
        release.complete(Unit)
        job.join()
    }

    @Test fun `backoff grows and is capped`() {
        val day = PodrollPreviewLoader.FAILURE_BASE_MS
        assertTrue(PodrollPreviewLoader.isDue(CachedPreview(0, null, 1), day))
        assertFalse(PodrollPreviewLoader.isDue(CachedPreview(0, null, 2), day))
        assertTrue(PodrollPreviewLoader.isDue(CachedPreview(0, null, 2), 2 * day))
        assertTrue(PodrollPreviewLoader.isDue(CachedPreview(0, null, 30), 14 * day))
        assertFalse(PodrollPreviewLoader.isDue(CachedPreview(0, null, 0), PodrollPreviewLoader.TTL_MS - 1))
    }
}
