// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import de.darksoon.radiowave.core.podcast.db.EpisodeDownloadEntity
import de.darksoon.radiowave.core.podcast.db.EpisodeEntity
import de.darksoon.radiowave.core.podcast.db.EpisodeStateEntity
import de.darksoon.radiowave.core.podcast.db.PodcastDao
import de.darksoon.radiowave.core.podcast.db.PodcastDatabase
import de.darksoon.radiowave.core.podcast.db.PodcastEntity
import de.darksoon.radiowave.core.podcast.model.DownloadStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PodcastDownloadManagerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: PodcastDatabase
    private lateinit var dao: PodcastDao
    private lateinit var files: DownloadFiles
    private lateinit var settings: DownloadSettings
    private lateinit var manager: PodcastDownloadManager
    private var podcastId = 0L

    @Before fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        db = Room.inMemoryDatabaseBuilder(context, PodcastDatabase::class.java).allowMainThreadQueries().build()
        dao = db.podcastDao()
        files = DownloadFiles(File(context.filesDir, "test_downloads")).also { it.deleteAll(); it.ensureDirectory() }
        settings = DownloadSettings(context).also { it.setAllowMobileData(false) }
        manager = PodcastDownloadManager(context, dao, files, settings, clock = { 9L })
        // The startup cleanup runs on its own thread and deletes files without a row; the
        // tests below write files before (or without) a row, so it has to be done first.
        runBlocking { manager.awaitStartupCleanup() }
    }

    @After fun tearDown() {
        db.close()
        files.deleteAll()
    }

    private suspend fun addEpisodes(vararg guids: String, audio: (String) -> String = { "https://cdn.example.com/$it.mp3" }): List<Long> {
        if (podcastId == 0L) {
            podcastId = dao.insertPodcast(PodcastEntity(feedUrl = "https://example.com/feed", title = "P", subscribedAtMs = 1))
        }
        return dao.insertEpisodes(
            guids.mapIndexed { index, guid ->
                EpisodeEntity(
                    podcastId = podcastId, guid = guid, title = guid, audioUrl = audio(guid),
                    mimeType = "audio/mpeg", publishedAtMs = 1_000L + index,
                )
            },
        )
    }

    private fun work(episodeId: Long): WorkInfo? =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(EpisodeDownloadWorker.uniqueName(episodeId)).get().firstOrNull()

    @Test fun `queueing stores the download and waits for an unmetered network`() = runTest {
        val id = addEpisodes("a").single()

        val result = manager.enqueue(id)

        assertTrue(result is EnqueueResult.Queued)
        val row = dao.getDownload(id)!!
        assertEquals(DownloadStatus.QUEUED.name, row.status)
        assertFalse(row.automatic)
        val info = work(id)!!
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertEquals(NetworkType.UNMETERED, info.constraints.requiredNetworkType)
        assertTrue(info.constraints.requiresStorageNotLow())
    }

    @Test fun `allowing mobile data re-plans waiting downloads`() = runTest {
        val id = addEpisodes("a").single()
        manager.enqueue(id)

        manager.setAllowMobileData(true)

        assertTrue(settings.allowMobileData.value)
        val active = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(EpisodeDownloadWorker.uniqueName(id)).get()
            .filter { !it.state.isFinished }
        assertEquals(NetworkType.CONNECTED, active.single().constraints.requiredNetworkType)
    }

    @Test fun `streams that can't be saved are refused`() = runTest {
        val id = addEpisodes("live", audio = { "https://cdn.example.com/$it/index.m3u8" }).single()
        assertEquals(EnqueueResult.NotDownloadable, manager.enqueue(id))
        assertNull(dao.getDownload(id))
        assertEquals(EnqueueResult.UnknownEpisode, manager.enqueue(999))
    }

    @Test fun `a finished download is not queued again`() = runTest {
        val id = addEpisodes("a").single()
        File(files.directory, "$id.mp3").writeBytes(ByteArray(3))
        dao.upsertDownload(
            EpisodeDownloadEntity(id, DownloadStatus.COMPLETED.name, 3, 3, "$id.mp3", "https://cdn.example.com/a.mp3", updatedAtMs = 1),
        )
        assertEquals(EnqueueResult.AlreadyDownloaded, manager.enqueue(id))
    }

    @Test fun `queueing right after start waits for the folder cleanup`() = runTest {
        val id = addEpisodes("a").single()
        val orphan = File(files.directory, "999.mp3").apply { writeBytes(ByteArray(4)) }

        val fresh = PodcastDownloadManager(context, dao, files, settings, clock = { 10L })
        fresh.enqueue(id)

        // The cleanup read the rows before the new one existed; it must be done by now and
        // not run on afterwards over the files of the new download.
        assertFalse(orphan.exists())
        files.partFile(id, dao.getDownload(id)!!.generation).writeBytes(ByteArray(7))
        fresh.awaitStartupCleanup()
        assertEquals(7L, files.usedBytes())
    }

    @Test fun `delete removes row, file and job`() = runTest {
        val id = addEpisodes("a").single()
        manager.enqueue(id)
        File(files.directory, "$id.mp3").writeBytes(ByteArray(3))
        dao.markDownloadCompleted(id, dao.getDownload(id)!!.generation, "$id.mp3", 3, 2)

        manager.delete(id)

        assertNull(dao.getDownload(id))
        assertFalse(File(files.directory, "$id.mp3").exists())
        assertEquals(WorkInfo.State.CANCELLED, work(id)!!.state)
    }

    @Test fun `delete all and storage figures`() = runTest {
        val (a, b) = addEpisodes("a", "b")
        File(files.directory, "$a.mp3").writeBytes(ByteArray(100))
        dao.upsertDownload(EpisodeDownloadEntity(a, DownloadStatus.COMPLETED.name, 100, 100, "$a.mp3", "x", updatedAtMs = 1))
        manager.enqueue(b)
        files.partFile(b, dao.getDownload(b)!!.generation).writeBytes(ByteArray(20))
        dao.upsertDownload(dao.getDownload(b)!!.copy(downloadedBytes = 20))

        val storage = manager.observeStorage().first()
        assertEquals(120L, storage.usedBytes)
        assertEquals(1, storage.downloadedEpisodes)

        assertTrue(manager.deleteAll())

        assertTrue(dao.getDownloads().isEmpty())
        assertEquals(0L, files.usedBytes())
        assertEquals(WorkInfo.State.CANCELLED, work(b)!!.state)
    }

    @Test fun `delete all removes the files even when the database refuses`() = runTest {
        val (a) = addEpisodes("a")
        File(files.directory, "$a.mp3").writeBytes(ByteArray(100))
        dao.upsertDownload(EpisodeDownloadEntity(a, DownloadStatus.COMPLETED.name, 100, 100, "$a.mp3", "x", updatedAtMs = 1))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER broken BEFORE DELETE ON episode_downloads BEGIN SELECT RAISE(ABORT, 'broken'); END",
        )

        assertFalse(manager.deleteAll())
        assertEquals(0L, files.usedBytes())
    }

    @Test fun `auto download fetches only the newest new episode of podcasts that want it`() = runTest {
        val (old, newest) = addEpisodes("old", "new")

        manager.onNewEpisodes(podcastId, listOf(old, newest))
        assertTrue("auto-download is off by default", dao.getDownloads().isEmpty())

        dao.setAutoDownload(podcastId, true)
        manager.onNewEpisodes(podcastId, listOf(old))
        assertTrue("the newest episode is not new: nothing to do", dao.getDownloads().isEmpty())

        manager.onNewEpisodes(podcastId, listOf(old, newest))
        val row = dao.getDownloads().single()
        assertEquals(newest, row.episodeId)
        assertTrue(row.automatic)
    }

    @Test fun `turning auto download on fetches the newest unplayed episode once`() = runTest {
        val (_, newest) = addEpisodes("old", "new")
        manager.setAutoDownload(podcastId, true)
        assertTrue(dao.getPodcast(podcastId)!!.autoDownload)
        assertEquals(newest, dao.getDownloads().single().episodeId)

        // Played newest episode: nothing is fetched.
        manager.delete(newest)
        dao.upsertState(EpisodeStateEntity(episodeId = newest, played = true, updatedAtMs = 1))
        manager.setAutoDownload(podcastId, false)
        manager.setAutoDownload(podcastId, true)
        assertTrue(dao.getDownloads().isEmpty())
    }

    @Test fun `deleting the downloads of a podcast`() = runTest {
        val (a, b) = addEpisodes("a", "b")
        manager.enqueue(a)
        manager.enqueue(b)
        manager.deleteForPodcast(podcastId)
        assertTrue(dao.getDownloads().isEmpty())
    }

    @Test fun `deleting and queueing again starts a new job generation`() = runTest {
        val id = addEpisodes("a").single()
        manager.enqueue(id)
        val first = dao.getDownload(id)!!.generation
        val firstJob = work(id)!!.id

        manager.delete(id)
        manager.enqueue(id)

        val second = dao.getDownload(id)!!
        assertTrue("new generation", second.generation > first)
        val jobs = WorkManager.getInstance(context).getWorkInfosForUniqueWork(EpisodeDownloadWorker.uniqueName(id)).get()
        val active = jobs.single { !it.state.isFinished }
        assertTrue(active.id != firstJob)
    }

    @Test fun `queueing a paused download again keeps its generation and partial file`() = runTest {
        val id = addEpisodes("a").single()
        manager.enqueue(id)
        val row = dao.getDownload(id)!!
        files.partFile(id, row.generation).writeBytes(ByteArray(5))
        dao.markDownloadStatus(id, row.generation, DownloadStatus.FAILED.name, "NETWORK", 3)

        manager.enqueue(id)

        assertEquals(row.generation, dao.getDownload(id)!!.generation)
        assertTrue(files.partFile(id, row.generation).exists())
    }
}
