// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.media3.common.Player
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.PlayerController
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.coordination.PlaybackSource
import de.darksoon.radiowave.core.podcast.data.EpisodeQueue
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.db.EpisodeDownloadEntity
import de.darksoon.radiowave.core.podcast.db.EpisodeEntity
import de.darksoon.radiowave.core.podcast.db.EpisodeStateEntity
import de.darksoon.radiowave.core.podcast.db.PodcastDao
import de.darksoon.radiowave.core.podcast.db.PodcastDatabase
import de.darksoon.radiowave.core.podcast.db.PodcastEntity
import de.darksoon.radiowave.core.podcast.download.DownloadFiles
import de.darksoon.radiowave.core.podcast.download.EpisodeInUse
import de.darksoon.radiowave.core.podcast.feed.FeedFetchResult
import de.darksoon.radiowave.core.podcast.feed.FeedFetcher
import de.darksoon.radiowave.core.podcast.model.DownloadStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File
import java.io.IOException

/** "Up next" in the real [PodcastPlayer], with a player that has no sound. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PodcastPlayerQueueTest {

    private class Settings : SettingsRepository(ApplicationProvider.getApplicationContext()) {
        private val state = MutableStateFlow(AppSettingsState.DEFAULTS)
        override val data = state
        override fun initialSnapshotBlocking() = state.value
        fun set(settings: AppSettingsState) {
            state.value = settings
        }
    }

    private class Radio : PlayerController {
        override val playerState: StateFlow<PlayerState> = MutableStateFlow(PlayerState())
        override suspend fun playStation(station: Station) = Unit
        override fun playPreviousStation(prepare: suspend (Station) -> Station?): Station? = null
        override fun playNextStation() = Unit
        override fun togglePlayPause() = Unit
        override fun pauseForExternalPlayback() = Unit
        override fun toggleMute() = Unit
        override fun ensureSessionPlayer(): Player = error("not used")
        override fun setAutomotivePerformanceModeEnabled(enabled: Boolean) = Unit
        override fun setOnSessionPlayerChangedListener(listener: ((Player) -> Unit)?) = Unit
        override fun sessionPlayer(): Player? = null
        override fun stop() = Unit
        override fun release() = Unit
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = Settings()
    private val coordinator = PlaybackCoordinator()
    private val inUse = EpisodeInUse()
    private val exo = FakeEpisodePlayer()
    private val files = DownloadFiles(File(context.filesDir, "player_test"))
    private lateinit var db: PodcastDatabase
    private lateinit var dao: PodcastDao
    private lateinit var queue: EpisodeQueue
    private lateinit var player: PodcastPlayer
    private var one = 0L
    private var two = 0L
    private var three = 0L

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, PodcastDatabase::class.java).allowMainThreadQueries().build()
        dao = db.podcastDao()
        queue = EpisodeQueue(context, dao)
        val noFeeds = object : FeedFetcher {
            override suspend fun fetch(url: String, etag: String?, lastModified: String?) =
                FeedFetchResult.NetworkError(IOException("offline"))
        }
        player = PodcastPlayer(
            context, PodcastRepository(dao, noFeeds), OkHttpClient(), coordinator, Radio(), settings,
            files, inUse, queue,
        ).also { it.createPlayer = { exo } }
        val podcast = dao.insertPodcast(PodcastEntity(feedUrl = "https://example.com/feed", title = "Show", subscribedAtMs = 1))
        val ids = dao.insertEpisodes(
            listOf("one", "two", "three").map {
                EpisodeEntity(podcastId = podcast, guid = it, title = it, audioUrl = "https://cdn.example.com/$it.mp3")
            },
        )
        one = ids[0]
        two = ids[1]
        three = ids[2]
    }

    @After fun tearDown() {
        player.onServiceDestroyed()
        settle()
        db.close()
    }

    /** Lets main thread and database threads finish what they have. */
    private fun settle() = repeat(10) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(5)
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        repeat(500) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("Timed out: $what (${player.state.value})")
    }

    private fun playing(id: Long) = exo.loadedId == id && player.state.value.isPlaying && player.state.value.episode?.id == id

    private fun start(id: Long) {
        player.play(id)
        waitFor("episode $id plays") { playing(id) }
    }

    private fun queued(): List<Long> = runBlocking { dao.getQueueIds() }

    @Test fun `goes on with the next episode, one after the other, then stops`() = runBlocking {
        queue.addLast(two)
        queue.addLast(three)
        dao.upsertState(EpisodeStateEntity(two, positionMs = 60_000, updatedAtMs = 1))
        start(one)
        assertEquals(listOf(two, three), queued())

        val endedSeen = mutableListOf<Long?>()
        exo.playToEnd()
        waitFor("second episode plays") {
            if (player.state.value.ended) endedSeen += player.state.value.episode?.id
            playing(two)
        }
        assertTrue("Android Auto would go back to the radio", endedSeen.isEmpty())
        assertTrue(dao.getState(one)!!.played)
        assertEquals("continues where it was left (3 s earlier)", two to 57_000L, exo.loaded.last())
        assertEquals(listOf(three), queued())
        assertEquals(two, inUse.id.value)
        assertEquals("resumed after a restart", two, player.lastEpisodeId())

        exo.playToEnd()
        waitFor("third episode plays") { playing(three) }
        assertTrue(queued().isEmpty())

        exo.playToEnd()
        waitFor("the end") { player.state.value.ended }
        assertFalse(player.state.value.isPlaying || player.state.value.isBuffering)
        assertNull("its download may go now", inUse.id.value)
        assertEquals(3, exo.loaded.size)
    }

    @Test fun `without automatic continuation the list stays as it is`() = runBlocking {
        queue.addLast(two)
        queue.setAutoContinue(false)
        start(one)
        exo.playToEnd()
        waitFor("the end") { player.state.value.ended }
        assertEquals(one, exo.loadedId)
        assertEquals(listOf(two), queued())
    }

    @Test fun `the sleep timer until the end of the episode stops there`() = runBlocking {
        queue.addLast(two)
        // What RadioPlayerManager does for SleepTimerMode.END_OF_EPISODE (see SleepTimerModesTest).
        coordinator.setEpisodeListener { ended -> if (ended) coordinator.pauseAll(except = PlaybackSource.RADIO) }
        start(one)
        exo.playToEnd()
        waitFor("the end") { player.state.value.ended }
        settle()
        assertFalse(exo.playWhenReady)
        assertEquals(one, exo.loadedId)
        assertEquals(listOf(two), queued())
    }

    @Test fun `a radio start in the moment of the change keeps the next episode silent`() = runBlocking {
        queue.addLast(two)
        start(one)
        exo.playToEnd()
        coordinator.onPlaybackStarting(PlaybackSource.RADIO)
        waitFor("decided") { player.state.value.ended || exo.loadedId == two }
        settle()
        assertFalse(exo.playWhenReady)
        assertFalse(player.state.value.isPlaying)
    }

    @Test fun `radio in between leaves the list, afterwards it goes on`() = runBlocking {
        queue.addLast(two)
        start(one)
        coordinator.onPlaybackStarting(PlaybackSource.RADIO)
        waitFor("paused") { !player.state.value.isPlaying }
        assertEquals(listOf(two), queued())

        start(one)
        exo.playToEnd()
        waitFor("second episode plays") { playing(two) }
    }

    @Test fun `next episode keeps the position of the current one`() = runBlocking {
        queue.addLast(two)
        start(one)
        player.seekTo(120_000)
        player.playNextInQueue()
        waitFor("second episode plays") { playing(two) }
        settle()
        assertEquals(120_000L, dao.getState(one)!!.positionMs)
        assertFalse(dao.getState(one)!!.played)
        assertTrue(queued().isEmpty())

        player.playNextInQueue() // nothing next: nothing happens
        settle()
        assertTrue(playing(two))
    }

    @Test fun `picking an episode takes only that one out of the list`() = runBlocking {
        listOf(one, two, three).forEach { queue.addLast(it) }
        start(two)
        assertEquals(listOf(one, three), queued())
    }

    @Test fun `on mobile data with Wi-Fi only the next stream waits instead of loading`() = runBlocking {
        settings.set(AppSettingsState.DEFAULTS.copy(allowMobileData = false))
        useMobileData()
        files.ensureDirectory()
        File(files.directory, "$one.mp3").writeBytes(ByteArray(5))
        dao.upsertDownload(EpisodeDownloadEntity(one, DownloadStatus.COMPLETED.name, 5, 5, "$one.mp3", "x", updatedAtMs = 1))
        queue.addLast(two)
        start(one) // the downloaded file needs no network

        exo.playToEnd()
        waitFor("the reason is shown") { player.state.value.error == PodcastPlaybackError.MOBILE_DATA_BLOCKED }
        settle()
        assertEquals("a play key tries the next one, not the old one", two, exo.loadedId)
        assertEquals(two, player.state.value.episode?.id)
        assertEquals("nothing is loaded over mobile data", Player.STATE_IDLE, exo.playbackState)
        assertFalse(exo.playWhenReady)
        assertFalse(player.state.value.ended || player.state.value.isBuffering)
    }

    private fun useMobileData() {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
    }
}
