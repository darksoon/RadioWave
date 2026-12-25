// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.podcast.db.EpisodeDownloadEntity
import de.darksoon.radiowave.core.podcast.db.EpisodeEntity
import de.darksoon.radiowave.core.podcast.db.PodcastDatabase
import de.darksoon.radiowave.core.podcast.db.PodcastEntity
import de.darksoon.radiowave.core.podcast.download.CleanupPlanner
import de.darksoon.radiowave.core.podcast.download.CleanupRules
import de.darksoon.radiowave.core.podcast.model.DownloadStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EpisodeQueueTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: PodcastDatabase
    private lateinit var queue: EpisodeQueue
    private var a = 0L
    private var b = 0L
    private var c = 0L

    @Before fun setUp() = runBlocking {
        context.deleteDatabase(DB_NAME)
        open()
        val dao = db.podcastDao()
        val podcast = dao.insertPodcast(
            PodcastEntity(feedUrl = "https://example.com/feed", title = "Show", artworkUrl = "https://example.com/a.jpg", subscribedAtMs = 1),
        )
        val ids = dao.insertEpisodes(
            listOf("a", "b", "c").map {
                EpisodeEntity(podcastId = podcast, guid = it, title = it, audioUrl = "https://cdn.example.com/$it.mp3")
            },
        )
        a = ids[0]
        b = ids[1]
        c = ids[2]
    }

    @After fun tearDown() {
        db.close()
        context.deleteDatabase(DB_NAME)
    }

    private fun open() {
        db = Room.databaseBuilder(context, PodcastDatabase::class.java, DB_NAME).allowMainThreadQueries().build()
        queue = EpisodeQueue(context, db.podcastDao())
    }

    private suspend fun ids() = queue.episodeIds.first()

    @Test fun `first, last, moving and removing`() = runBlocking {
        assertNull(queue.firstId())
        assertTrue(queue.addLast(a))
        assertTrue(queue.addLast(b))
        assertTrue(queue.addFirst(c))
        assertEquals(listOf(c, a, b), ids())

        queue.addLast(c) // already lined up: keeps its place
        assertEquals(listOf(c, a, b), ids())
        queue.addFirst(b) // moves, never twice
        assertEquals(listOf(b, c, a), ids())

        queue.moveDown(b)
        assertEquals(listOf(c, b, a), ids())
        queue.moveUp(a)
        assertEquals(listOf(c, a, b), ids())
        queue.moveUp(c)
        queue.moveDown(b)
        queue.moveUp(999)
        assertEquals(listOf(c, a, b), ids())

        queue.remove(a)
        assertEquals(c, queue.firstId())
        assertEquals(listOf(c, b), ids())
        queue.clear()
        assertTrue(ids().isEmpty())
    }

    @Test fun `list and switch survive a restart`() = runBlocking {
        assertTrue("on by default", queue.autoContinue.value)
        queue.addLast(b)
        queue.addLast(a)
        queue.setAutoContinue(false)
        db.close()

        open()
        assertEquals(listOf(b, a), ids())
        assertFalse(queue.autoContinue.value)
        val first = queue.episodes.first().first()
        assertEquals("b", first.episode.title)
        assertEquals("Show", first.podcastTitle)
        assertEquals("https://example.com/a.jpg", first.artworkUrl)
    }

    @Test fun `episodes go with their podcast and unknown ones are left out`() = runBlocking {
        queue.addLast(a)
        queue.addLast(999)
        assertEquals(listOf(a), ids())
        db.podcastDao().deletePodcast(db.podcastDao().getPodcasts().single().id)
        assertTrue(ids().isEmpty())
    }

    @Test fun `the cleanup leaves downloads alone that are up next`() = runBlocking {
        val dao = db.podcastDao()
        for (id in listOf(a, b)) {
            dao.upsertDownload(
                EpisodeDownloadEntity(id, DownloadStatus.COMPLETED.name, 9, 9, "$id.mp3", "x", automatic = true, updatedAtMs = id),
            )
        }
        val rules = CleanupRules(maxBytes = 1, keepPerPodcast = 1, includeManual = true)
        assertEquals(listOf(a), CleanupPlanner.plan(dao.getCleanupCandidates(), rules, null).map { it.download.episodeId })
        queue.addLast(a)
        assertTrue(CleanupPlanner.plan(dao.getCleanupCandidates(), rules, null).isEmpty())
    }

    private companion object {
        const val DB_NAME = "queue-test.db"
    }
}
