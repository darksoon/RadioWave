// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Builds a version-4 database by hand (DDL copied from `schemas/.../4.json`), fills it with
 * favorites, then opens it with the real [RadioWaveDatabase] and all migrations. Room runs
 * [DatabaseMigrations.MIGRATION_4_5] and afterwards validates every table against the v5
 * entities — a migration that doesn't match the entities fails here with
 * "Migration didn't properly handle ...".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DatabaseMigration4To5Test {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var database: RadioWaveDatabase? = null

    @Before
    fun setUp() {
        context.deleteDatabase(DB_NAME)
    }

    @After
    fun tearDown() {
        database?.close()
        context.deleteDatabase(DB_NAME)
    }

    @Test
    fun `migration 4 to 5 keeps every favorite and starts them without a folder`() = runBlocking {
        createVersion4Database()

        val db = openMigratedDatabase()
        val favorites = db.favoriteDao().getAllFavorites().first()

        assertEquals(listOf("uuid-1", "uuid-2"), favorites.map { it.stationUuid })
        val first = favorites.first()
        assertEquals("Station One", first.stationName)
        assertEquals("https://one.example/live", first.streamUrl)
        assertEquals("rock,pop", first.tags)
        assertEquals(128, first.bitrate)
        assertEquals(1_700_000_000_000L, first.addedAt)
        assertEquals(0, first.sortOrder)
        assertTrue(favorites.all { it.folderId == null })
        assertTrue(db.favoriteFolderDao().getAllFoldersOnce().isEmpty())
    }

    @Test
    fun `migrated database supports folders and clears them on delete`() = runBlocking {
        createVersion4Database()

        val db = openMigratedDatabase()
        val folderDao = db.favoriteFolderDao()
        val favoriteDao = db.favoriteDao()

        val car = folderDao.createFolder("Auto")
        val work = folderDao.createFolder("Arbeit")
        favoriteDao.setFolder("uuid-1", car)
        favoriteDao.setFolder("uuid-2", work)
        assertEquals(listOf(0, 1), folderDao.getAllFoldersOnce().map { it.sortOrder })
        assertEquals(car, favoriteDao.getAllFavorites().first().first { it.stationUuid == "uuid-1" }.folderId)

        folderDao.deleteFolder(car)

        val favorites = favoriteDao.getAllFavorites().first()
        assertEquals(2, favorites.size)
        assertNull(favorites.first { it.stationUuid == "uuid-1" }.folderId)
        assertEquals(work, favorites.first { it.stationUuid == "uuid-2" }.folderId)
        assertEquals(listOf("Arbeit"), folderDao.getAllFoldersOnce().map { it.name })
    }

    private fun openMigratedDatabase(): RadioWaveDatabase {
        return Room.databaseBuilder(context, RadioWaveDatabase::class.java, DB_NAME)
            .addMigrations(
                DatabaseMigrations.MIGRATION_1_2,
                DatabaseMigrations.MIGRATION_2_3,
                DatabaseMigrations.MIGRATION_3_4,
                DatabaseMigrations.MIGRATION_4_5,
                // The database is newer than v5 now; the chain must reach the current version.
                DatabaseMigrations.MIGRATION_5_6,
                DatabaseMigrations.MIGRATION_6_7,
            )
            .allowMainThreadQueries()
            .build()
            .also { database = it }
    }

    private fun createVersion4Database() {
        val file = context.getDatabasePath(DB_NAME)
        file.parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            VERSION_4_SCHEMA.forEach(db::execSQL)
            db.execSQL(
                "INSERT INTO favorites (stationUuid, stationName, streamUrl, tags, bitrate, addedAt, sortOrder) " +
                    "VALUES ('uuid-1', 'Station One', 'https://one.example/live', 'rock,pop', 128, 1700000000000, 0)",
            )
            db.execSQL(
                "INSERT INTO favorites (stationUuid, stationName, streamUrl, addedAt, sortOrder) " +
                    "VALUES ('uuid-2', 'Station Two', 'https://two.example/live', 1700000000001, 1)",
            )
            db.version = 4
        } finally {
            db.close()
        }
    }

    private companion object {
        const val DB_NAME = "migration-4-5-test.db"

        /** createSql + setupQueries of `schemas/de.darksoon.radiowave.core.database.RadioWaveDatabase/4.json`. */
        val VERSION_4_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `stations` (`uuid` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                "`streamUrl` TEXT NOT NULL, `homepageUrl` TEXT, `faviconUrl` TEXT, `country` TEXT, " +
                "`countryCode` TEXT, `language` TEXT, `tags` TEXT, `codec` TEXT, `bitrate` INTEGER, " +
                "`cachedAt` INTEGER NOT NULL, PRIMARY KEY(`uuid`))",
            "CREATE TABLE IF NOT EXISTS `favorites` (`stationUuid` TEXT NOT NULL, `stationName` TEXT NOT NULL, " +
                "`streamUrl` TEXT NOT NULL, `homepageUrl` TEXT, `faviconUrl` TEXT, `country` TEXT, " +
                "`countryCode` TEXT, `language` TEXT, `tags` TEXT, `codec` TEXT, `bitrate` INTEGER, " +
                "`addedAt` INTEGER NOT NULL, `sortOrder` INTEGER NOT NULL, PRIMARY KEY(`stationUuid`))",
            "CREATE TABLE IF NOT EXISTS `recent_stations` (`stationUuid` TEXT NOT NULL, `stationName` TEXT NOT NULL, " +
                "`streamUrl` TEXT NOT NULL, `homepageUrl` TEXT, `faviconUrl` TEXT, `country` TEXT, " +
                "`countryCode` TEXT, `language` TEXT, `tags` TEXT, `codec` TEXT, `bitrate` INTEGER, " +
                "`lastPlayedAt` INTEGER NOT NULL, `playCount` INTEGER NOT NULL, PRIMARY KEY(`stationUuid`))",
            "CREATE TABLE IF NOT EXISTS `custom_stations` (`uuid` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                "`streamUrl` TEXT NOT NULL, `homepageUrl` TEXT, `faviconUrl` TEXT, `genre` TEXT, `country` TEXT, " +
                "`addedAt` INTEGER NOT NULL, PRIMARY KEY(`uuid`))",
            "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '37da1a937efeb62e7028f61f9c17e0f6')",
        )
    }
}
