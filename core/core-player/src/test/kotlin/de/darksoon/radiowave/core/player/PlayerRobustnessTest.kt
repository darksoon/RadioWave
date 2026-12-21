// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player

import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.model.AppSettings
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.preload.PreloadedRedirects
import de.darksoon.radiowave.core.player.visualizer.AudioVisualizerTap
import androidx.media3.common.Player
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import de.darksoon.radiowave.core.model.PlayerNotice
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.robolectric.shadows.ShadowSystemClock
import java.lang.reflect.Proxy
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Controller-level checks for 1.0.24: HLS/Ogg titles reach the same state as ICY titles, and
 * a station that ran dry repeatedly starts with the larger buffer.
 */
@UnstableApi
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerRobustnessTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val controllers = mutableListOf<PlayerControllerImpl>()
    private val settings = PlaybackTestSettings()
    private var elapsedMs = 1_000_000L
    private var wallMs = 1_700_000_000_000L
    private val health = StreamHealthStore.inMemory(elapsedClock = { elapsedMs }, wallClock = { wallMs })

    @After fun release() = controllers.forEach { it.release() }

    private fun createController(): PlayerControllerImpl {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        return PlayerControllerImpl(
            context,
            PlaybackTestStations(),
            settings,
            FakeCoverArtRepository(),
            AudioVisualizerTap(),
            PlaybackCoordinator(),
            PreloadedRedirects(),
            health,
        ).also(controllers::add)
    }

    private val station = Station(uuid = "s1", name = "Radio Example", streamUrl = "https://example.test/live.m3u8")

    @Test fun `hls id3 title runs through the ICY pipeline into the player state`() = runTest {
        val controller = createController()
        controller.testSetPlayerState(PlayerState(currentStation = station, isPlaying = true))

        controller.testOnInStreamMetadata(
            Metadata(TextInformationFrame("TIT2", null, listOf("Song")), TextInformationFrame("TPE1", null, listOf("Band"))),
        )

        val meta = controller.playerState.value.metadata
        assertEquals("Song", meta?.title)
        assertEquals("Band", meta?.artist)
        assertEquals("Band - Song", meta?.rawTitle)
    }

    @Test fun `ogg vorbis comment title reaches the player state`() = runTest {
        val controller = createController()
        controller.testSetPlayerState(PlayerState(currentStation = station, isPlaying = true))

        controller.testOnInStreamMetadata(Metadata(VorbisComment("TITLE", "Song"), VorbisComment("ARTIST", "Band")))

        assertEquals("Song", controller.playerState.value.metadata?.title)
        assertEquals("Band", controller.playerState.value.metadata?.artist)
    }

    @Test fun `metadata without a title leaves the state alone`() = runTest {
        val controller = createController()
        controller.testSetPlayerState(PlayerState(currentStation = station, isPlaying = true))

        controller.testOnInStreamMetadata(Metadata(VorbisComment("ENCODER", "libopus")))

        assertNull(controller.playerState.value.metadata)
    }

    @Test fun `station with two rebuffers in ten minutes starts with the large buffer`() {
        // Timeshift guard (on by default) already means LARGE; test the plain medium profile.
        settings.update { it.copy(timeshiftGuard = false, bufferProfile = AppSettings.BUFFER_MEDIUM) }
        val controller = createController()
        assertEquals(AppSettings.BUFFER_MEDIUM, controller.testSelectedBufferProfile("s1"))

        health.recordRebuffer("s1")
        elapsedMs += 5 * 60_000L
        health.recordRebuffer("s1")

        assertEquals(AppSettings.BUFFER_LARGE, controller.testSelectedBufferProfile("s1"))
        // Other stations keep the user's profile.
        assertEquals(AppSettings.BUFFER_MEDIUM, controller.testSelectedBufferProfile("s2"))
    }

    // ---- silence ----

    /** A session player that plays (READY + playWhenReady); everything else returns defaults. */
    private fun playingPlayer(): Player = Proxy.newProxyInstance(
        Player::class.java.classLoader,
        arrayOf(Player::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "isPlaying", "getPlayWhenReady" -> true
            "getPlaybackState" -> Player.STATE_READY
            else -> when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                else -> null
            }
        }
    } as Player

    @Test fun `first silence switches the stream, the second only shows a notice`() = runTest {
        val controller = createController()
        controller.testSetPlayerState(PlayerState(currentStation = station, isPlaying = true))

        controller.testHandleStreamSilence(playingPlayer())
        assertTrue("failover started", controller.testIsStreamFailoverActive())
        assertTrue(controller.playerState.value.isLoading)
        assertNull(controller.playerState.value.notice)
        // A silent stream is no failed start: the URL keeps a clean record.
        assertNull(health.stats(station.streamUrl))

        advanceUntilIdle()
        controller.testSetPlayerState(controller.playerState.value.copy(isPlaying = true, isLoading = false, isBuffering = false))
        controller.testHandleStreamSilence(playingPlayer())
        assertFalse("no second failover", controller.testIsStreamFailoverActive())
        assertEquals(PlayerNotice.SilentStream, controller.playerState.value.notice)
    }

    @Test fun `stale silence report of an earlier stream is ignored`() = runTest {
        val controller = createController()
        controller.testSetPlayerState(PlayerState(currentStation = station, isPlaying = true))

        controller.testHandleStreamSilence(playingPlayer(), stale = true)

        assertFalse(controller.testIsStreamFailoverActive())
        assertFalse(controller.playerState.value.isLoading)
    }

    @Test fun `silence while muted does nothing`() = runTest {
        val controller = createController()
        controller.testSetPlayerState(PlayerState(currentStation = station, isPlaying = true, isMuted = true))

        controller.testHandleStreamSilence(playingPlayer())

        assertFalse(controller.testIsStreamFailoverActive())
        assertNull(controller.playerState.value.notice)
    }

    // ---- HLS #EXTINF ----

    private fun playlist(title: String): HlsMediaPlaylist {
        val text = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:10
            #EXT-X-MEDIA-SEQUENCE:1
            #EXTINF:10,$title
            seg1.aac
            #EXTINF:10,$title
            seg2.aac
        """.trimIndent()
        return HlsPlaylistParser().parse(
            android.net.Uri.parse("https://example.test/live.m3u8"),
            text.byteInputStream(),
        ) as HlsMediaPlaylist
    }

    @Test fun `extinf title is used only after a grace period without ID3`() = runTest {
        val controller = createController()
        controller.testSetPlayerState(PlayerState(currentStation = station, isPlaying = true))
        val list = playlist("Band - Song")

        controller.testUseHlsPlaylistTitle(list, 0L)
        controller.testUseHlsPlaylistTitle(list, 0L)
        assertNull("still in the grace period", controller.playerState.value.metadata)

        controller.testUseHlsPlaylistTitle(list, 0L)
        assertEquals("Song", controller.playerState.value.metadata?.title)
    }

    @Test fun `ID3 titles win over extinf`() = runTest {
        val controller = createController()
        controller.testSetPlayerState(PlayerState(currentStation = station, isPlaying = true))
        controller.testOnInStreamMetadata(
            Metadata(TextInformationFrame("TIT2", null, listOf("Real Song")), TextInformationFrame("TPE1", null, listOf("Real Band"))),
        )
        val list = playlist("Other - Thing")

        repeat(4) { controller.testUseHlsPlaylistTitle(list, 0L) }

        assertEquals("Real Song", controller.playerState.value.metadata?.title)
    }

    // ---- low-load throttle ----

    @Test fun `in low-load mode a title inside the throttle window is delivered afterwards`() = runTest {
        val controller = createController()
        controller.testSetLowLoadMode(true)
        controller.testSetPlayerState(PlayerState(currentStation = station, isPlaying = true))

        controller.testOfferStreamTitle("Band - One")
        assertEquals("One", controller.playerState.value.metadata?.title)
        controller.testOfferStreamTitle("Band - Two")
        assertEquals("throttled for now", "One", controller.playerState.value.metadata?.title)

        ShadowSystemClock.advanceBy(Duration.ofMillis(3_000))
        advanceTimeBy(3_000)
        assertEquals("delivered after the window", "Two", controller.playerState.value.metadata?.title)
    }
}
