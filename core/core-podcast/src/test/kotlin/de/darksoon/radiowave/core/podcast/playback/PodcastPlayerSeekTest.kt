// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.player.PlayerController
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.podcast.data.EpisodeQueue
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.db.EpisodeEntity
import de.darksoon.radiowave.core.podcast.db.PodcastDatabase
import de.darksoon.radiowave.core.podcast.db.PodcastEntity
import de.darksoon.radiowave.core.podcast.download.DownloadFiles
import de.darksoon.radiowave.core.podcast.download.EpisodeInUse
import de.darksoon.radiowave.core.podcast.feed.FeedFetchResult
import de.darksoon.radiowave.core.podcast.feed.FeedFetcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo
import java.io.File
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PodcastPlayerSeekTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = PodcastTestSettings()
    private val radioState = MutableStateFlow(PlayerState())
    private val radio = Proxy.newProxyInstance(
        PlayerController::class.java.classLoader,
        arrayOf(PlayerController::class.java),
    ) { _, method, _ -> if (method.name == "getPlayerState") radioState else null } as PlayerController
    private lateinit var db: PodcastDatabase
    private lateinit var repository: PodcastRepository
    private lateinit var player: PodcastPlayer
    private var first = 0L
    private var second = 0L

    @Before fun setUp() {
        useMobileData()
        db = Room.inMemoryDatabaseBuilder(context, PodcastDatabase::class.java).allowMainThreadQueries().build()
        repository = PodcastRepository(
            db.podcastDao(),
            object : FeedFetcher {
                override suspend fun fetch(url: String, etag: String?, lastModified: String?): FeedFetchResult =
                    error("No feed is loaded here")
            },
        )
        runBlocking {
            val podcastId = db.podcastDao().insertPodcast(PodcastEntity(feedUrl = "https://example.com/feed", title = "P", subscribedAtMs = 1))
            val ids = db.podcastDao().insertEpisodes(listOf("a", "b").map { episode(podcastId, it) })
            first = ids[0]
            second = ids[1]
            repository.savePosition(first, 60_000L, HOUR_MS)
            repository.savePosition(second, 5_000L, HOUR_MS)
        }
        player = PodcastPlayer(
            context,
            repository,
            OkHttpClient(),
            PlaybackCoordinator(),
            radio,
            settings,
            DownloadFiles(File(context.filesDir, "player_test")),
            EpisodeInUse(),
            EpisodeQueue(context, db.podcastDao()),
        )
    }

    @After fun tearDown() {
        player.onServiceDestroyed()
        shadowOf(Looper.getMainLooper()).idle()
        db.close()
    }

    @Test fun `seeking moves the loaded episode while it is shown`() {
        startFirst()
        player.seekTo(20_000L)
        assertEquals(20_000L, player.sessionPlayer().currentPosition)
        assertEquals(20_000L, player.state.value.positionMs)
    }

    @Test fun `controls of a refused episode leave the loaded one alone`() {
        startFirst()
        player.pause()
        settings.data.value = settings.data.value.copy(allowMobileData = false)
        shadowOf(Looper.getMainLooper()).idle()

        player.play(second)
        waitUntil("the refused episode is shown") { player.state.value.episode?.id == second }
        assertEquals(PodcastPlaybackError.MOBILE_DATA_BLOCKED, player.state.value.error)
        assertEquals(first.toString(), player.sessionPlayer().currentMediaItem?.mediaId)

        player.seekTo(20_000L)
        player.skipForward()
        player.skipBack()

        assertEquals(START_MS, player.sessionPlayer().currentPosition)
        assertEquals(5_000L, player.state.value.positionMs)
        waitUntil("the pause is stored") { storedPosition(first) == START_MS }
        assertEquals(5_000L, storedPosition(second))
    }

    private fun startFirst() {
        player.play(first)
        waitUntil("the episode is loaded") { player.sessionPlayer().currentMediaItem?.mediaId == first.toString() }
        assertEquals(START_MS, player.sessionPlayer().currentPosition)
    }

    private fun storedPosition(episodeId: Long): Long? = runBlocking { repository.getEpisode(episodeId)?.positionMs }

    // Nothing listens on port 1: the episode is loaded into the player but never plays.
    private fun episode(podcastId: Long, guid: String) = EpisodeEntity(
        podcastId = podcastId, guid = guid, title = guid, audioUrl = "http://127.0.0.1:1/$guid.mp3", durationMs = HOUR_MS,
    )

    /** The database answers on its own threads and hands the result to the main looper. */
    private fun waitUntil(what: String, condition: () -> Boolean) {
        repeat(500) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        fail("Timed out: $what")
    }

    private fun useMobileData() {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        shadowOf(connectivity).setActiveNetworkInfo(
            ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_MOBILE, 0, true, true),
        )
        shadowOf(connectivity).setNetworkCapabilities(
            connectivity.activeNetwork!!,
            NetworkCapabilities().also { shadowOf(it).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR) },
        )
    }

    private companion object {
        const val HOUR_MS = 3_600_000L

        /** 60 s stored, minus the 3 s an episode is rewound when it is resumed. */
        const val START_MS = 57_000L
    }
}

private class PodcastTestSettings : SettingsRepository(ApplicationProvider.getApplicationContext()) {
    override val data = MutableStateFlow(AppSettingsState().copy(allowMobileData = true))
    override fun initialSnapshotBlocking() = data.value
}
