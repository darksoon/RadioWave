// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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

/**
 * Builds a version-1 podcast database by hand (DDL from `schemas/…/1.json`), fills it, then
 * opens it with the real [PodcastDatabase] and [PodcastMigrations]. Room validates every table
 * against the version-2 entities after the migration, so a migration that doesn't match them
 * fails here with "Migration didn't properly handle …".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PodcastMigration1To2Test {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var database: PodcastDatabase? = null

    @Before fun setUp() {
        context.deleteDatabase(DB_NAME)
    }

    @After fun tearDown() {
        database?.close()
        context.deleteDatabase(DB_NAME)
    }

    @Test fun `subscriptions, episodes and progress survive the migration`() = runBlocking {
        createVersion1Database()
        val dao = openMigratedDatabase().podcastDao()

        val podcast = dao.getPodcast(1)!!
        assertEquals("https://example.com/feed.xml", podcast.feedUrl)
        assertEquals("Test & Friends", podcast.title)
        assertEquals("\"etag\"", podcast.etag)
        assertFalse("auto-download starts off", podcast.autoDownload)

        val episodes = dao.observeEpisodes(1).first()
        assertEquals(listOf("ep-2", "ep-1"), episodes.map { it.episode.guid })
        val ep1 = episodes.first { it.episode.guid == "ep-1" }
        assertEquals(120_000L, ep1.positionMs)
        assertFalse(ep1.played)
        assertNull(ep1.episode.chapters)
        assertNull(ep1.episode.chaptersUrl)
        assertNull(ep1.downloadStatus)
        assertTrue(episodes.first { it.episode.guid == "ep-2" }.played)
        assertEquals(1, dao.observePodcasts().first().single().unplayedCount)
    }

    @Test fun `migrated database stores downloads, chapters and auto-download`() = runBlocking {
        createVersion1Database()
        val dao = openMigratedDatabase().podcastDao()

        dao.setAutoDownload(1, true)
        assertTrue(dao.getPodcast(1)!!.autoDownload)

        val entity = dao.getEpisodeEntities(1).first { it.guid == "ep-1" }
        dao.updateEpisodes(listOf(entity.copy(chapters = "[{\"s\":0,\"t\":\"Intro\"}]", chaptersUrl = "https://example.com/c.json")))
        dao.upsertDownload(
            EpisodeDownloadEntity(
                episodeId = entity.id,
                status = DownloadStatus.COMPLETED.name,
                downloadedBytes = 10,
                totalBytes = 10,
                fileName = "${entity.id}.mp3",
                sourceUrl = entity.audioUrl,
                updatedAtMs = 5,
            ),
        )
        val loaded = dao.getEpisode(entity.id)!!
        assertEquals("https://example.com/c.json", loaded.episode.chaptersUrl)
        assertEquals(DownloadStatus.COMPLETED.name, loaded.downloadStatus)
        assertEquals("${entity.id}.mp3", loaded.downloadFileName)
        assertEquals(10L, loaded.downloadTotalBytes)

        // Downloads go with their podcast (cascade over episodes).
        dao.deletePodcast(1)
        assertTrue(dao.getDownloads().isEmpty())
    }

    private fun openMigratedDatabase(): PodcastDatabase =
        Room.databaseBuilder(context, PodcastDatabase::class.java, DB_NAME)
            .addMigrations(*PodcastMigrations.ALL)
            .allowMainThreadQueries()
            .build()
            .also { database = it }

    private fun createVersion1Database() {
        val file = context.getDatabasePath(DB_NAME)
        file.parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            VERSION_1_SCHEMA.forEach(db::execSQL)
            db.execSQL(
                "INSERT INTO podcasts (id, feedUrl, title, etag, lastRefreshedAtMs, subscribedAtMs) " +
                    "VALUES (1, 'https://example.com/feed.xml', 'Test & Friends', '\"etag\"', 10, 5)",
            )
            db.execSQL(
                "INSERT INTO episodes (id, podcastId, guid, title, audioUrl, mimeType, publishedAtMs, durationMs) " +
                    "VALUES (1, 1, 'ep-1', 'One', 'https://cdn.example.com/1.mp3', 'audio/mpeg', 1000, 3600000)",
            )
            db.execSQL(
                "INSERT INTO episodes (id, podcastId, guid, title, audioUrl, publishedAtMs) " +
                    "VALUES (2, 1, 'ep-2', 'Two', 'https://cdn.example.com/2.mp3', 2000)",
            )
            db.execSQL("INSERT INTO episode_state (episodeId, positionMs, played, updatedAtMs) VALUES (1, 120000, 0, 7)")
            db.execSQL("INSERT INTO episode_state (episodeId, positionMs, played, updatedAtMs) VALUES (2, 0, 1, 8)")
            db.version = 1
        } finally {
            db.close()
        }
    }

    private companion object {
        const val DB_NAME = "podcast-migration-1-2-test.db"

        /** createSql + indices + setupQueries of `schemas/…PodcastDatabase/1.json`. */
        val VERSION_1_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `podcasts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`feedUrl` TEXT NOT NULL, `title` TEXT NOT NULL, `author` TEXT, `description` TEXT, " +
                "`artworkUrl` TEXT, `websiteUrl` TEXT, `etag` TEXT, `lastModified` TEXT, " +
                "`lastRefreshedAtMs` INTEGER, `subscribedAtMs` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_podcasts_feedUrl` ON `podcasts` (`feedUrl`)",
            "CREATE TABLE IF NOT EXISTS `episodes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`podcastId` INTEGER NOT NULL, `guid` TEXT NOT NULL, `title` TEXT NOT NULL, `description` TEXT, " +
                "`audioUrl` TEXT NOT NULL, `mimeType` TEXT, `publishedAtMs` INTEGER, `durationMs` INTEGER, " +
                "`artworkUrl` TEXT, FOREIGN KEY(`podcastId`) REFERENCES `podcasts`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_episodes_podcastId_guid` ON `episodes` (`podcastId`, `guid`)",
            "CREATE INDEX IF NOT EXISTS `index_episodes_podcastId_publishedAtMs` ON `episodes` (`podcastId`, `publishedAtMs`)",
            "CREATE TABLE IF NOT EXISTS `episode_state` (`episodeId` INTEGER NOT NULL, `positionMs` INTEGER NOT NULL, " +
                "`played` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, PRIMARY KEY(`episodeId`), " +
                "FOREIGN KEY(`episodeId`) REFERENCES `episodes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '5219f0fdcd86e1e4bcbe9e5a10d6098a')",
        )
    }
}
