// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A version-2 database (DDL from `schemas/…/2.json`, as in 1.0.24 and 1.0.25) opened with the
 * current [PodcastDatabase]: Room compares every table with the entities after the migration.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PodcastMigration2To3Test {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var database: PodcastDatabase? = null

    @Before fun setUp() {
        context.deleteDatabase(DB_NAME)
    }

    @After fun tearDown() {
        database?.close()
        context.deleteDatabase(DB_NAME)
    }

    @Test fun `podcasts, progress and downloads survive and Up next starts empty`() = runBlocking {
        createVersion2Database()
        val dao = Room.databaseBuilder(context, PodcastDatabase::class.java, DB_NAME)
            .addMigrations(*PodcastMigrations.ALL)
            .allowMainThreadQueries()
            .build()
            .also { database = it }
            .podcastDao()

        assertTrue(dao.getPodcast(1)!!.autoDownload)
        val episode = dao.getEpisode(7)!!
        assertEquals("ep-1", episode.episode.guid)
        assertEquals(120_000L, episode.positionMs)
        assertEquals("COMPLETED", episode.downloadStatus)
        assertEquals("7.mp3", episode.downloadFileName)

        assertTrue(dao.observeQueue().first().isEmpty())
        dao.replaceQueue(listOf(7L))
        assertEquals("Show", dao.observeQueue().first().single().podcastTitle)
        assertTrue(dao.getCleanupCandidates().single().queued)
    }

    private fun createVersion2Database() {
        val file = context.getDatabasePath(DB_NAME)
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            VERSION_2_SCHEMA.forEach(db::execSQL)
            db.execSQL("INSERT INTO podcasts (id, feedUrl, title, subscribedAtMs, autoDownload) VALUES (1, 'https://example.com/feed.xml', 'Show', 5, 1)")
            db.execSQL("INSERT INTO episodes (id, podcastId, guid, title, audioUrl) VALUES (7, 1, 'ep-1', 'One', 'https://cdn.example.com/1.mp3')")
            db.execSQL("INSERT INTO episode_state (episodeId, positionMs, played, updatedAtMs) VALUES (7, 120000, 0, 9)")
            db.execSQL(
                "INSERT INTO episode_downloads (episodeId, status, downloadedBytes, totalBytes, fileName, sourceUrl, automatic, updatedAtMs, generation) " +
                    "VALUES (7, 'COMPLETED', 10, 10, '7.mp3', 'x', 1, 9, 3)",
            )
        }
    }

    private companion object {
        const val DB_NAME = "podcast-migration-2-3.db"

        val VERSION_2_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `podcasts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `feedUrl` TEXT NOT NULL, `title` TEXT NOT NULL, `author` TEXT, `description` TEXT, `artworkUrl` TEXT, `websiteUrl` TEXT, `etag` TEXT, `lastModified` TEXT, `lastRefreshedAtMs` INTEGER, `subscribedAtMs` INTEGER NOT NULL, `autoDownload` INTEGER NOT NULL DEFAULT 0)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_podcasts_feedUrl` ON `podcasts` (`feedUrl`)",
            "CREATE TABLE IF NOT EXISTS `episodes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `podcastId` INTEGER NOT NULL, `guid` TEXT NOT NULL, `title` TEXT NOT NULL, `description` TEXT, `audioUrl` TEXT NOT NULL, `mimeType` TEXT, `publishedAtMs` INTEGER, `durationMs` INTEGER, `artworkUrl` TEXT, `chapters` TEXT, `chaptersUrl` TEXT, FOREIGN KEY(`podcastId`) REFERENCES `podcasts`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_episodes_podcastId_guid` ON `episodes` (`podcastId`, `guid`)",
            "CREATE INDEX IF NOT EXISTS `index_episodes_podcastId_publishedAtMs` ON `episodes` (`podcastId`, `publishedAtMs`)",
            "CREATE TABLE IF NOT EXISTS `episode_state` (`episodeId` INTEGER NOT NULL, `positionMs` INTEGER NOT NULL, `played` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, PRIMARY KEY(`episodeId`), FOREIGN KEY(`episodeId`) REFERENCES `episodes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS `episode_downloads` (`episodeId` INTEGER NOT NULL, `status` TEXT NOT NULL, `downloadedBytes` INTEGER NOT NULL, `totalBytes` INTEGER, `fileName` TEXT, `sourceUrl` TEXT NOT NULL, `validator` TEXT, `error` TEXT, `automatic` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, `generation` INTEGER NOT NULL, PRIMARY KEY(`episodeId`), FOREIGN KEY(`episodeId`) REFERENCES `episodes`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '30cfc68593b2afa4f200031699e6547f')",
            "PRAGMA user_version = 2",
        )
    }
}
