// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player

import de.darksoon.radiowave.core.model.AppSettings
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Adaptive buffer, silence decision and reliability-based stream choice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StreamRobustnessPolicyTest {
    private var elapsedMs = 10_000_000L
    private var wallMs = 1_700_000_000_000L
    private fun store() = StreamHealthStore.inMemory(elapsedClock = { elapsedMs }, wallClock = { wallMs })

    // ---- adaptive buffer ----

    @Test fun `two rebuffers within ten minutes boost the station`() {
        val store = store()
        assertFalse(store.recordRebuffer("s1"))
        elapsedMs += 9 * 60_000L
        assertTrue(store.recordRebuffer("s1"))
        assertTrue(store.isBufferBoosted("s1"))
        assertFalse(store.isBufferBoosted("other"))
    }

    @Test fun `rebuffers further apart than ten minutes do not boost`() {
        val store = store()
        store.recordRebuffer("s1")
        elapsedMs += 11 * 60_000L
        assertFalse(store.recordRebuffer("s1"))
        assertFalse(store.isBufferBoosted("s1"))
    }

    @Test fun `boost expires after a while`() {
        val store = store()
        store.recordRebuffer("s1")
        store.recordRebuffer("s1")
        wallMs += StreamHealthStore.BOOST_TTL_MS + 1
        assertFalse(store.isBufferBoosted("s1"))
    }

    @Test fun `boost and reliability survive a restart of the app`() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val prefs = { context.getSharedPreferences("stream_health_test", android.content.Context.MODE_PRIVATE) }
        val first = StreamHealthStore(prefs, { elapsedMs }, { wallMs })
        first.recordRebuffer("s1")
        first.recordRebuffer("s1")
        repeat(3) { first.recordStartFailure("https://a.test/stream") }

        val second = StreamHealthStore(prefs, { elapsedMs }, { wallMs })
        assertTrue(second.isBufferBoosted("s1"))
        assertTrue(second.isUnreliable("https://a.test/stream"))
    }

    @Test fun `buffer profile selection keeps the user setting as a floor`() {
        assertEquals(AppSettings.BUFFER_MEDIUM, selectBufferProfile(AppSettings.BUFFER_MEDIUM, false, false, false))
        assertEquals(AppSettings.BUFFER_LARGE, selectBufferProfile(AppSettings.BUFFER_MEDIUM, false, false, true))
        assertEquals(AppSettings.BUFFER_LARGE, selectBufferProfile(AppSettings.BUFFER_SMALL, false, false, true))
        assertEquals(AppSettings.BUFFER_LARGE, selectBufferProfile(AppSettings.BUFFER_LARGE, false, false, false))
        assertEquals(AppSettings.BUFFER_SMALL, selectBufferProfile(AppSettings.BUFFER_LARGE, true, false, false))
        // Android Auto / thermal: SMALL stays, no boost (and so no player rebuild when zapping).
        assertEquals(AppSettings.BUFFER_SMALL, selectBufferProfile(AppSettings.BUFFER_MEDIUM, true, false, true))
        assertEquals(AppSettings.BUFFER_SMALL, selectBufferProfile(AppSettings.BUFFER_LARGE, true, true, true))
        assertEquals(AppSettings.BUFFER_MEDIUM, selectBufferProfile("unknown", false, false, false))
    }

    @Test fun `rebuffer counts only with validated internet and outside settling times`() {
        val now = 1_000_000L
        assertTrue(shouldCountRebuffer(now, lastNetworkChangeMs = 0L, lastResumeMs = 0L, networkValidated = true))
        assertFalse("no validated network", shouldCountRebuffer(now, 0L, 0L, networkValidated = false))
        assertFalse("network state unknown", shouldCountRebuffer(now, 0L, 0L, networkValidated = null))
        assertFalse("just after a network change", shouldCountRebuffer(now, now - 29_000L, 0L, true))
        assertTrue(shouldCountRebuffer(now, now - 31_000L, 0L, true))
        assertFalse("just after a resume", shouldCountRebuffer(now, 0L, now - 9_000L, true))
        assertTrue(shouldCountRebuffer(now, 0L, now - 11_000L, true))
    }

    // ---- silence ----

    private fun silence(
        isPlaying: Boolean = true,
        playWhenReady: Boolean = true,
        userPaused: Boolean = false,
        stopping: Boolean = false,
        muted: Boolean = false,
        ducked: Boolean = false,
        recoveryBusy: Boolean = false,
        used: Boolean = false,
    ) = decideSilenceAction(isPlaying, playWhenReady, userPaused, stopping, muted, ducked, recoveryBusy, used)

    @Test fun `first silent phase switches the stream, the next one only shows a notice`() {
        assertEquals(SilenceAction.SWITCH_STREAM, silence())
        assertEquals(SilenceAction.NOTICE, silence(used = true))
    }

    @Test fun `silence is ignored when paused, muted, ducked or busy`() {
        assertEquals(SilenceAction.IGNORE, silence(isPlaying = false))
        assertEquals(SilenceAction.IGNORE, silence(playWhenReady = false))
        assertEquals(SilenceAction.IGNORE, silence(userPaused = true))
        assertEquals(SilenceAction.IGNORE, silence(stopping = true))
        assertEquals(SilenceAction.IGNORE, silence(muted = true))
        assertEquals(SilenceAction.IGNORE, silence(ducked = true))
        assertEquals(SilenceAction.IGNORE, silence(recoveryBusy = true))
    }

    // ---- reliability ----

    @Test fun `only a failed start with working internet is recorded`() {
        assertTrue(shouldRecordStartFailure(streamReachedReady = false, networkValidated = true, silent = false))
        assertTrue("unknown network still counts", shouldRecordStartFailure(false, null, false))
        assertFalse("drop-out after READY", shouldRecordStartFailure(true, true, false))
        assertFalse("no internet", shouldRecordStartFailure(false, false, false))
        assertFalse("silent stream", shouldRecordStartFailure(false, true, silent = true))
    }

    @Test fun `unreliable mark expires after a day, records after three weeks`() {
        val store = store()
        val url = "https://a.test/stream"
        repeat(3) { store.recordStartFailure(url) }
        assertTrue(store.isUnreliable(url))

        wallMs += StreamHealthStore.UNRELIABLE_TTL_MS + 1
        assertFalse("new chance after a day", store.isUnreliable(url))
        assertEquals(3, store.stats(url)?.failures)

        wallMs += StreamHealthStore.STATS_TTL_MS
        assertEquals(null, store.stats(url))
        assertEquals(0.5, store.score(url), 0.0001)
        // An expired record starts from zero.
        store.recordStartFailure(url)
        assertEquals(1, store.stats(url)?.failures)
        assertFalse(store.isUnreliable(url))
    }

    @Test fun `start statistics decide reliability`() {
        val store = store()
        val url = "https://a.test/stream"
        assertEquals(0.5, store.score(url), 0.0001)
        store.recordStartSuccess(url)
        repeat(2) { store.recordStartFailure(url) }
        assertFalse("two failures are not enough", store.isUnreliable(url))
        store.recordStartFailure(url)
        assertTrue(store.isUnreliable(url))
        assertEquals(1, store.stats(url)?.successes)
        assertEquals(3, store.stats(url)?.failures)
    }

    // Same homepage = same station identity (duplicateKey), as for real directory variants.
    private val original = Station(
        uuid = "one",
        name = "Radio",
        streamUrl = "https://example.test/a",
        homepageUrl = "https://radio.example.test",
        bitrate = 128,
    )

    @Test fun `failover skips an unreliable variant while another one is left`() {
        val store = store()
        val flaky = original.copy(uuid = "two", streamUrl = "https://example.test/b", bitrate = 128)
        val solid = original.copy(uuid = "three", streamUrl = "https://example.test/c", bitrate = 96)
        repeat(4) { store.recordStartFailure(flaky.streamUrl) }

        val chosen = selectFailoverStream(
            original,
            listOf(original, flaky, solid),
            emptySet(),
            isUnreliable = store::isUnreliable,
            reliabilityScore = store::score,
        )
        assertEquals(solid.streamUrl, chosen?.streamUrl)
    }

    @Test fun `failover breaks a tie by the better start record`() {
        val store = store()
        val b = original.copy(uuid = "two", streamUrl = "https://example.test/b")
        val c = original.copy(uuid = "three", streamUrl = "https://example.test/c")
        repeat(3) { store.recordStartSuccess(c.streamUrl) }

        val chosen = selectFailoverStream(original, listOf(original, b, c), emptySet(), store::isUnreliable, store::score)
        assertEquals(c.streamUrl, chosen?.streamUrl)
    }

    @Test fun `start prefers the more reliable of two equal variants`() = runTest {
        val store = store()
        val b = original.copy(uuid = "two", streamUrl = "https://example.test/b")
        repeat(3) { store.recordStartSuccess(b.streamUrl) }
        store.recordStartFailure(original.streamUrl)
        val repository = object : PlaybackTestStations() {
            override suspend fun getCachedStationVariants(station: Station) = listOf(original, b)
        }
        val settings = PlaybackTestSettings().apply { update { it.copy(defaultAudioQuality = AppSettings.QUALITY_MEDIUM) } }

        val resolved = StreamQualityResolver(repository, settings, store) { false }.resolve(original, false)
        assertEquals(b.streamUrl, resolved.streamUrl)
    }

    @Test fun `start avoids an unreliable variant even if its bitrate fits better`() = runTest {
        val store = store()
        val low = original.copy(uuid = "two", streamUrl = "https://example.test/low", bitrate = 64)
        repeat(5) { store.recordStartFailure(original.streamUrl) }
        val repository = object : PlaybackTestStations() {
            override suspend fun getCachedStationVariants(station: Station) = listOf(original, low)
        }
        val settings = PlaybackTestSettings().apply { update { it.copy(defaultAudioQuality = AppSettings.QUALITY_MEDIUM) } }

        val resolved = StreamQualityResolver(repository, settings, store) { false }.resolve(original, false)
        assertEquals(low.streamUrl, resolved.streamUrl)
    }

    @Test fun `without a reliability record the bitrate choice is unchanged`() = runTest {
        val low = original.copy(uuid = "two", streamUrl = "https://example.test/low", bitrate = 64)
        val repository = object : PlaybackTestStations() {
            override suspend fun getCachedStationVariants(station: Station) = listOf(original, low)
        }
        val settings = PlaybackTestSettings().apply { update { it.copy(defaultAudioQuality = AppSettings.QUALITY_MEDIUM) } }

        val resolved = StreamQualityResolver(repository, settings, store()) { false }.resolve(original, false)
        assertEquals(original.streamUrl, resolved.streamUrl)
    }
}
