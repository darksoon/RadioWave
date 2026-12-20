// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.podcast.db.EpisodeDownloadEntity
import de.darksoon.radiowave.core.podcast.db.EpisodeEntity
import de.darksoon.radiowave.core.podcast.db.PodcastDao
import de.darksoon.radiowave.core.podcast.db.PodcastDatabase
import de.darksoon.radiowave.core.podcast.db.PodcastEntity
import de.darksoon.radiowave.core.podcast.model.DownloadStatus
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadRunnerTest {

    @get:Rule val tmp = TemporaryFolder()

    private val server = MockWebServer()
    private lateinit var db: PodcastDatabase
    private lateinit var dao: PodcastDao
    private lateinit var files: DownloadFiles
    private lateinit var runner: DownloadRunner
    private val audio = ByteArray(10_000) { (it % 7).toByte() }

    @Before fun setUp() {
        server.start()
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), PodcastDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.podcastDao()
        files = DownloadFiles(File(tmp.root, "downloads"))
        runner = DownloadRunner(dao, files, EpisodeDownloader(OkHttpClient()), usableSpace = { Long.MAX_VALUE / 2 }, clock = { 5L })
    }

    @After fun tearDown() {
        db.close()
        server.shutdown()
    }

    private suspend fun episodeWithDownload(path: String = "/ep.mp3", mime: String? = "audio/mpeg"): Long {
        val podcastId = dao.insertPodcast(PodcastEntity(feedUrl = "https://example.com/feed", title = "P", subscribedAtMs = 1))
        val url = server.url(path).toString()
        val episodeId = dao.insertEpisodes(listOf(EpisodeEntity(podcastId = podcastId, guid = "g", title = "E", audioUrl = url, mimeType = mime))).single()
        dao.upsertDownload(EpisodeDownloadEntity(episodeId = episodeId, status = DownloadStatus.QUEUED.name, sourceUrl = url, updatedAtMs = 1, generation = GEN))
        return episodeId
    }

    @Test fun `successful download is stored as complete file`() = runTest {
        val id = episodeWithDownload()
        server.enqueue(MockResponse().setBody(Buffer().write(audio)).setHeader("Content-Type", "audio/mpeg"))

        assertEquals(DownloadRunner.Outcome.DONE, runner.run(id, GEN, attempt = 0))

        val row = dao.getDownload(id)!!
        assertEquals(DownloadStatus.COMPLETED.name, row.status)
        assertEquals("$id.mp3", row.fileName)
        assertEquals(audio.size.toLong(), row.totalBytes)
        assertArrayEquals(audio, File(files.directory, "$id.mp3").readBytes())
        assertFalse(files.partFile(id, GEN).exists())
        // The joined episode now reports the download.
        val episode = dao.getEpisode(id)!!
        assertEquals(DownloadStatus.COMPLETED.name, episode.downloadStatus)
        assertEquals("$id.mp3", episode.downloadFileName)
    }

    @Test fun `network errors are retried, then the download fails`() = runTest {
        val id = episodeWithDownload()
        server.enqueue(MockResponse().setResponseCode(503))
        assertEquals(DownloadRunner.Outcome.RETRY, runner.run(id, GEN, attempt = 0))
        assertEquals(DownloadStatus.QUEUED.name, dao.getDownload(id)!!.status)
        assertEquals(DownloadError.NETWORK.name, dao.getDownload(id)!!.error)

        server.enqueue(MockResponse().setResponseCode(503))
        assertEquals(DownloadRunner.Outcome.FAILED, runner.run(id, GEN, attempt = DownloadPolicy.MAX_ATTEMPTS - 1))
        assertEquals(DownloadStatus.FAILED.name, dao.getDownload(id)!!.status)
    }

    @Test fun `http errors fail at once`() = runTest {
        val id = episodeWithDownload()
        server.enqueue(MockResponse().setResponseCode(404))
        assertEquals(DownloadRunner.Outcome.FAILED, runner.run(id, GEN, attempt = 0))
        val row = dao.getDownload(id)!!
        assertEquals(DownloadStatus.FAILED.name, row.status)
        assertEquals(DownloadError.HTTP.name, row.error)
    }

    @Test fun `a deleted download does nothing`() = runTest {
        val id = episodeWithDownload()
        dao.deleteDownload(id)
        assertEquals(DownloadRunner.Outcome.DONE, runner.run(id, GEN, attempt = 0))
        assertEquals(0, server.requestCount)
    }

    @Test fun `download deleted while running leaves no file behind`() = runTest {
        val id = episodeWithDownload()
        server.enqueue(MockResponse().setBody(Buffer().write(audio)).setHeader("Content-Type", "audio/mpeg"))
        val deletingRunner = DownloadRunner(
            dao,
            files,
            EpisodeDownloader(OkHttpClient()),
            // Called right before the transfer starts: the user deletes the download now.
            usableSpace = { kotlinx.coroutines.runBlocking { dao.deleteDownload(id) }; Long.MAX_VALUE / 2 },
            clock = { 5L },
        )
        assertEquals(DownloadRunner.Outcome.DONE, deletingRunner.run(id, GEN, attempt = 0))
        assertNull(dao.getDownload(id))
        assertEquals(0L, files.usedBytes())
    }

    @Test fun `hls episodes are not downloadable`() = runTest {
        val id = episodeWithDownload(path = "/live.m3u8", mime = "application/x-mpegURL")
        assertEquals(DownloadRunner.Outcome.FAILED, runner.run(id, GEN, attempt = 0))
        assertEquals(DownloadError.NOT_DOWNLOADABLE.name, dao.getDownload(id)!!.error)
        assertEquals(0, server.requestCount)
    }

    @Test fun `a changed enclosure address restarts from zero`() = runTest {
        val id = episodeWithDownload()
        files.ensureDirectory()
        files.partFile(id, GEN).writeBytes(ByteArray(100))
        dao.upsertDownload(
            dao.getDownload(id)!!.copy(sourceUrl = "https://old.example.com/ep.mp3", validator = "\"old\"", downloadedBytes = 100),
        )
        server.enqueue(MockResponse().setBody(Buffer().write(audio)).setHeader("Content-Type", "audio/mpeg"))

        assertEquals(DownloadRunner.Outcome.DONE, runner.run(id, GEN, attempt = 0))
        assertNull(server.takeRequest().getHeader("Range"))
        assertTrue(File(files.directory, "$id.mp3").length() == audio.size.toLong())
    }

    @Test fun `a job of an older generation writes nothing`() = runTest {
        val id = episodeWithDownload()
        // Deleted and queued again: the row now belongs to a newer job.
        dao.upsertDownload(dao.getDownload(id)!!.copy(generation = GEN + 1))
        assertEquals(DownloadRunner.Outcome.DONE, runner.run(id, GEN, attempt = 0))
        assertEquals(0, server.requestCount)
        assertEquals(DownloadStatus.QUEUED.name, dao.getDownload(id)!!.status)
    }

    @Test fun `an older job finishing late leaves the new job's row and file alone`() = runTest {
        val id = episodeWithDownload()
        server.enqueue(MockResponse().setBody(Buffer().write(audio)).setHeader("Content-Type", "audio/mpeg"))
        val newGeneration = GEN + 1
        val lateRunner = DownloadRunner(
            dao,
            files,
            EpisodeDownloader(OkHttpClient()),
            // While the old job transfers, the user deletes and queues the episode again.
            usableSpace = {
                kotlinx.coroutines.runBlocking {
                    dao.upsertDownload(dao.getDownload(id)!!.copy(status = DownloadStatus.QUEUED.name, generation = newGeneration, downloadedBytes = 0))
                }
                files.partFile(id, newGeneration).writeBytes(ByteArray(7))
                Long.MAX_VALUE / 2
            },
            clock = { 5L },
        )
        assertEquals(DownloadRunner.Outcome.DONE, lateRunner.run(id, GEN, attempt = 0))

        val row = dao.getDownload(id)!!
        assertEquals(DownloadStatus.QUEUED.name, row.status)
        assertEquals(newGeneration, row.generation)
        assertFalse("no finished file of the old job", File(files.directory, "$id.mp3").exists())
        assertFalse(files.partFile(id, GEN).exists())
        assertEquals(7L, files.partFile(id, newGeneration).length())
    }

    @Test fun `without validator the stored size allows resuming`() = runTest {
        val id = episodeWithDownload()
        files.ensureDirectory()
        files.partFile(id, GEN).writeBytes(audio.copyOfRange(0, 4_000))
        dao.upsertDownload(dao.getDownload(id)!!.copy(downloadedBytes = 4_000, totalBytes = audio.size.toLong(), validator = null))
        server.enqueue(
            MockResponse().setResponseCode(206)
                .setBody(Buffer().write(audio.copyOfRange(4_000, audio.size)))
                .setHeader("Content-Type", "audio/mpeg")
                .setHeader("Content-Range", "bytes 4000-${audio.size - 1}/${audio.size}"),
        )

        assertEquals(DownloadRunner.Outcome.DONE, runner.run(id, GEN, attempt = 0))
        assertEquals("bytes=4000-", server.takeRequest().getHeader("Range"))
        assertArrayEquals(audio, File(files.directory, "$id.mp3").readBytes())
    }

    @Test fun `a job stopped too often gives up`() = runTest {
        val id = episodeWithDownload()
        assertEquals(DownloadRunner.Outcome.FAILED, runner.run(id, GEN, attempt = DownloadPolicy.MAX_RUNS))
        assertEquals(DownloadStatus.FAILED.name, dao.getDownload(id)!!.status)
        assertEquals(0, server.requestCount)
    }

    private companion object {
        const val GEN = 1_000L
    }
}
