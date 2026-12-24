// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.database.entity.SongHistoryEntity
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
 * Builds a version-5 database by hand (DDL copied from `schemas/.../5.json`), fills it with
 * favorites, a folder and recents, then opens it with the real [RadioWaveDatabase]. Room runs
 * [DatabaseMigrations.MIGRATION_5_6] and validates every table (including the new
 * `song_history` table and its index) against the v6 entities.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DatabaseMigration5To6Test {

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
    fun `migration 5 to 6 keeps favorites, folders and recents`() = runBlocking {
        createVersion5Database()

        val db = openMigratedDatabase()

        val favorites = db.favoriteDao().getAllFavorites().first()
        assertEquals(listOf("uuid-1", "uuid-2"), favorites.map { it.stationUuid })
        assertEquals("Station One", favorites.first().stationName)
        assertEquals(1L, favorites.first().folderId)
        assertNull(favorites.last().folderId)
        assertEquals(listOf("Auto"), db.favoriteFolderDao().getAllFoldersOnce().map { it.name })
        assertEquals(listOf("uuid-2"), db.recentDao().getRecent(10).first().map { it.stationUuid })
    }

    @Test
    fun `migrated database starts with an empty song history that works`() = runBlocking {
        createVersion5Database()

        val dao = openMigratedDatabase().songHistoryDao()
        assertEquals(0, dao.countAll())

        dao.insert(entry("uuid-1", "Queen - Bohemian Rhapsody", playedAt = 1_000))
        dao.insert(entry("uuid-1", "ABBA - Waterloo", playedAt = 2_000))

        val entries = dao.observeForStation("uuid-1", 10).first()
        assertEquals(listOf("ABBA - Waterloo", "Queen - Bohemian Rhapsody"), entries.map { it.rawTitle })
        assertEquals("ABBA - Waterloo", dao.latestForStation("uuid-1")?.rawTitle)
    }

    @Test
    fun `song history index exists after the migration`() {
        createVersion5Database()
        openMigratedDatabase().songHistoryDao()

        val sqlite = database!!.openHelper.readableDatabase
        sqlite.query("PRAGMA index_list(`song_history`)").use { cursor ->
            val names = mutableListOf<String>()
            val nameColumn = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) names += cursor.getString(nameColumn)
            assertTrue(names.toString(), "index_song_history_stationUuid_playedAt" in names)
        }
    }

    @Test
    fun `insertAndTrim keeps the newest entries per station only`() = runBlocking {
        createVersion5Database()
        val dao = openMigratedDatabase().songHistoryDao()

        // Another station's entry is not touched by this station's limit.
        dao.insert(entry("uuid-2", "Old - Song", playedAt = 10))
        for (index in 1..5) {
            dao.insertAndTrim(entry("uuid-1", "Artist - Song $index", playedAt = 1_000L + index), keepPerStation = 3)
        }

        assertEquals(3, dao.countForStation("uuid-1"))
        assertEquals(1, dao.countForStation("uuid-2"))
        assertEquals(
            listOf("Artist - Song 5", "Artist - Song 4", "Artist - Song 3"),
            dao.observeForStation("uuid-1", 10).first().map { it.rawTitle },
        )
    }

    @Test
    fun `entries with the same time are ordered by insertion`() = runBlocking {
        createVersion5Database()
        val dao = openMigratedDatabase().songHistoryDao()

        dao.insert(entry("uuid-1", "First", playedAt = 5_000))
        dao.insert(entry("uuid-1", "Second", playedAt = 5_000))
        dao.trimStation("uuid-1", keep = 1)

        assertEquals(listOf("Second"), dao.observeForStation("uuid-1", 10).first().map { it.rawTitle })
    }

    @Test
    fun `deleteOlderThan and clearAll`() = runBlocking {
        createVersion5Database()
        val dao = openMigratedDatabase().songHistoryDao()

        dao.insert(entry("uuid-1", "Old", playedAt = 100))
        dao.insert(entry("uuid-1", "New", playedAt = 300))
        dao.deleteOlderThan(200)
        assertEquals(listOf("New"), dao.observeForStation("uuid-1", 10).first().map { it.rawTitle })

        dao.insert(entry("uuid-2", "Other", playedAt = 300))
        dao.deleteStation("uuid-1")
        assertEquals(0, dao.countForStation("uuid-1"))
        assertEquals(1, dao.countForStation("uuid-2"))

        dao.clearAll()
        assertEquals(0, dao.countAll())
    }

    private fun entry(station: String, raw: String, playedAt: Long) = SongHistoryEntity(
        stationUuid = station,
        stationName = "Station",
        rawTitle = raw,
        artist = raw.substringBefore(" - ", missingDelimiterValue = "").ifEmpty { null },
        title = raw.substringAfter(" - "),
        playedAt = playedAt,
    )

    private fun openMigratedDatabase(): RadioWaveDatabase {
        return Room.databaseBuilder(context, RadioWaveDatabase::class.java, DB_NAME)
            .addMigrations(
                DatabaseMigrations.MIGRATION_1_2,
                DatabaseMigrations.MIGRATION_2_3,
                DatabaseMigrations.MIGRATION_3_4,
                DatabaseMigrations.MIGRATION_4_5,
                DatabaseMigrations.MIGRATION_5_6,
                DatabaseMigrations.MIGRATION_6_7,
            )
            .allowMainThreadQueries()
            .build()
            .also { database = it }
    }

    private fun createVersion5Database() {
        val file = context.getDatabasePath(DB_NAME)
        file.parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            VERSION_5_SCHEMA.forEach(db::execSQL)
            db.execSQL("INSERT INTO favorite_folders (id, name, sortOrder, createdAt) VALUES (1, 'Auto', 0, 1700000000000)")
            db.execSQL(
                "INSERT INTO favorites (stationUuid, stationName, streamUrl, tags, bitrate, addedAt, sortOrder, folderId) " +
                    "VALUES ('uuid-1', 'Station One', 'https://one.example/live', 'rock,pop', 128, 1700000000000, 0, 1)",
            )
            db.execSQL(
                "INSERT INTO favorites (stationUuid, stationName, streamUrl, addedAt, sortOrder) " +
                    "VALUES ('uuid-2', 'Station Two', 'https://two.example/live', 1700000000001, 1)",
            )
            db.execSQL(
                "INSERT INTO recent_stations (stationUuid, stationName, streamUrl, lastPlayedAt, playCount) " +
                    "VALUES ('uuid-2', 'Station Two', 'https://two.example/live', 1700000000002, 3)",
            )
            db.version = 5
        } finally {
            db.close()
        }
    }

    private companion object {
        const val DB_NAME = "migration-5-6-test.db"

        /** createSql + setupQueries of `schemas/de.darksoon.radiowave.core.database.RadioWaveDatabase/5.json`. */
        val VERSION_5_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `stations` (`uuid` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                "`streamUrl` TEXT NOT NULL, `homepageUrl` TEXT, `faviconUrl` TEXT, `country` TEXT, " +
                "`countryCode` TEXT, `language` TEXT, `tags` TEXT, `codec` TEXT, `bitrate` INTEGER, " +
                "`cachedAt` INTEGER NOT NULL, PRIMARY KEY(`uuid`))",
            "CREATE TABLE IF NOT EXISTS `favorites` (`stationUuid` TEXT NOT NULL, `stationName` TEXT NOT NULL, " +
                "`streamUrl` TEXT NOT NULL, `homepageUrl` TEXT, `faviconUrl` TEXT, `country` TEXT, " +
                "`countryCode` TEXT, `language` TEXT, `tags` TEXT, `codec` TEXT, `bitrate` INTEGER, " +
                "`addedAt` INTEGER NOT NULL, `sortOrder` INTEGER NOT NULL, `folderId` INTEGER, " +
                "PRIMARY KEY(`stationUuid`))",
            "CREATE TABLE IF NOT EXISTS `recent_stations` (`stationUuid` TEXT NOT NULL, `stationName` TEXT NOT NULL, " +
                "`streamUrl` TEXT NOT NULL, `homepageUrl` TEXT, `faviconUrl` TEXT, `country` TEXT, " +
                "`countryCode` TEXT, `language` TEXT, `tags` TEXT, `codec` TEXT, `bitrate` INTEGER, " +
                "`lastPlayedAt` INTEGER NOT NULL, `playCount` INTEGER NOT NULL, PRIMARY KEY(`stationUuid`))",
            "CREATE TABLE IF NOT EXISTS `custom_stations` (`uuid` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                "`streamUrl` TEXT NOT NULL, `homepageUrl` TEXT, `faviconUrl` TEXT, `genre` TEXT, `country` TEXT, " +
                "`addedAt` INTEGER NOT NULL, PRIMARY KEY(`uuid`))",
            "CREATE TABLE IF NOT EXISTS `favorite_folders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, 'b8b04bcc4e61edd338021640c93fbc4c')",
        )
    }
}
