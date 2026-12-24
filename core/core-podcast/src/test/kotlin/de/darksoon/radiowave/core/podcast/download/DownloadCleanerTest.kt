// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.podcast.db.EpisodeDownloadEntity
import de.darksoon.radiowave.core.podcast.db.EpisodeEntity
import de.darksoon.radiowave.core.podcast.db.EpisodeStateEntity
import de.darksoon.radiowave.core.podcast.db.PodcastDao
import de.darksoon.radiowave.core.podcast.db.PodcastDatabase
import de.darksoon.radiowave.core.podcast.db.PodcastEntity
import de.darksoon.radiowave.core.podcast.model.DownloadStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
class DownloadCleanerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: PodcastDatabase
    private lateinit var dao: PodcastDao
    private lateinit var files: DownloadFiles
    private val settings = DownloadSettings(context)
    private val inUse = EpisodeInUse()
    private val log = CleanupLog(context)
    private var databaseOpened = 0
    private lateinit var cleaner: DownloadCleaner
    private var podcastId = 0L

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, PodcastDatabase::class.java).allowMainThreadQueries().build()
        dao = db.podcastDao()
        files = DownloadFiles(File(context.filesDir, "test_cleanup")).also { it.deleteAll(); it.ensureDirectory() }
        cleaner = DownloadCleaner({ databaseOpened++; dao }, files, settings, inUse, log, clock = { 77L })
        podcastId = dao.insertPodcast(PodcastEntity(feedUrl = "https://example.com/feed", title = "Show", subscribedAtMs = 1))
    }

    @After fun tearDown() {
        db.close()
        files.deleteAll()
    }

    private suspend fun downloaded(guid: String, played: Boolean = false, automatic: Boolean = true): Long {
        val id = dao.insertEpisodes(
            listOf(EpisodeEntity(podcastId = podcastId, guid = guid, title = guid, audioUrl = "https://cdn.example.com/$guid.mp3")),
        ).single()
        File(files.directory, "$id.mp3").writeBytes(ByteArray(10))
        dao.upsertDownload(
            EpisodeDownloadEntity(
                id, DownloadStatus.COMPLETED.name, 10, 10, "$id.mp3", "x",
                automatic = automatic, updatedAtMs = id, generation = 1,
            ),
        )
        if (played) dao.upsertState(EpisodeStateEntity(id, played = true, updatedAtMs = 1))
        return id
    }

    private fun fileOf(id: Long) = File(files.directory, "$id.mp3")

    @Test fun `deletes row and file, keeps episode and progress, and writes down what went`() = runBlocking {
        val heard = downloaded("heard", played = true)
        val fresh = downloaded("fresh")
        val byHand = downloaded("by hand", played = true, automatic = false)
        settings.setCleanupRules(CleanupRules(deletePlayed = true))

        cleaner.clean()

        assertNull(dao.getDownload(heard))
        assertFalse(fileOf(heard).exists())
        assertTrue(dao.getEpisode(heard)!!.played)
        for (kept in listOf(fresh, byHand)) {
            assertNotNull(dao.getDownload(kept))
            assertTrue(fileOf(kept).exists())
        }
        val entry = CleanedDownload("heard", "Show", 10, CleanupReason.PLAYED, 77L)
        assertEquals(CleanupHistory(listOf(entry), unseen = 1), log.history.value)
        // Read back from disk by the next process.
        assertEquals(log.history.value, CleanupLog(context).history.value)
        log.markSeen()
        assertEquals(CleanupHistory(listOf(entry), unseen = 0), CleanupLog(context).history.value)
    }

    @Test fun `running and failed downloads are no candidates`() = runBlocking {
        val id = downloaded("a", played = true)
        for (status in listOf(DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING, DownloadStatus.FAILED)) {
            dao.upsertDownload(dao.getDownload(id)!!.copy(status = status.name))
            assertTrue(dao.getCleanupCandidates().isEmpty())
        }
    }

    @Test fun `a download queued again keeps its row`() = runBlocking {
        val id = downloaded("a", played = true)
        dao.upsertDownload(dao.getDownload(id)!!.copy(generation = 2))
        assertEquals(0, dao.deleteCompletedDownload(id, generation = 1))
        assertEquals(1, dao.deleteCompletedDownload(id, generation = 2))
    }

    @Test fun `started or lined up after the plan was made, a download stays`() = runBlocking {
        val id = downloaded("a")
        dao.upsertState(EpisodeStateEntity(id, positionMs = 5, updatedAtMs = 1))
        assertEquals(0, dao.deleteCompletedDownload(id, generation = 1))
        dao.upsertState(EpisodeStateEntity(id, played = true, updatedAtMs = 2))
        dao.replaceQueue(listOf(id))
        assertEquals(0, dao.deleteCompletedDownload(id, generation = 1))
        dao.replaceQueue(emptyList())
        assertEquals(1, dao.deleteCompletedDownload(id, generation = 1))
    }

    @Test fun `the episode in the player is safe until it is released`() = runBlocking {
        val id = downloaded("a", played = true)
        settings.setCleanupRules(CleanupRules(deletePlayed = true))
        inUse.claim(id)
        assertTrue(cleaner.clean().isEmpty())
        assertTrue(fileOf(id).exists())

        inUse.release(id + 1) // another episode: no effect
        assertTrue(cleaner.clean().isEmpty())
        inUse.release(id)
        assertEquals(1, cleaner.clean().size)
    }

    @Test fun `a claim waits for a running cleanup`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val cleanup = async { inUse.whileNobodyClaims { started.complete(Unit); finish.await() } }
        started.await()
        val claim = async { inUse.claim(5L) }
        delay(50)
        assertFalse(claim.isCompleted)
        assertNull(inUse.id.value)
        finish.complete(Unit)
        claim.await()
        cleanup.await()
        assertEquals(5L, inUse.id.value)
    }

    @Test fun `the preview tells what new rules would delete without deleting it`() = runBlocking {
        val id = downloaded("a", played = true)
        downloaded("b")
        assertEquals(CleanupPreview(1, 10), cleaner.preview(CleanupRules(deletePlayed = true)))
        assertEquals(CleanupPreview(0, 0), cleaner.preview(CleanupRules()))
        assertTrue(fileOf(id).exists())
    }

    @Test fun `with all rules off the database is not even opened`() = runBlocking {
        val job = cleaner.start(this)
        delay(200)
        job.cancel()
        assertEquals(0, databaseOpened)
    }

    @Test fun `rules survive a restart`() {
        val rules = CleanupRules(deletePlayed = true, keepPerPodcast = 3, maxBytes = CleanupRules.SIZE_CHOICES[2], includeManual = true)
        assertEquals("off by default", CleanupRules(), settings.cleanupRules.value)
        settings.setCleanupRules(rules)
        assertEquals(rules, DownloadSettings(context).cleanupRules.value)
    }
}
