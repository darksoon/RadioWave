// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.database.entity.ListeningDayEntity
import de.darksoon.radiowave.core.database.entity.ListeningSongEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * Builds a version-6 database by hand (DDL copied from `schemas/.../6.json`), fills every
 * table, then opens it with the real [RadioWaveDatabase]. Room runs
 * [DatabaseMigrations.MIGRATION_6_7] and validates every table against the v7 entities.
 * Also covers the queries of the new ListeningStatsDao on that migrated database.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DatabaseMigration6To7Test {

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
    fun `migration 6 to 7 keeps all existing data`() = runBlocking {
        createVersion6Database()

        val db = openMigratedDatabase()

        val favorite = db.favoriteDao().getAllFavorites().first().single()
        assertEquals("uuid-1", favorite.stationUuid)
        assertEquals("Station One", favorite.stationName)
        assertEquals(1L, favorite.folderId)
        assertEquals(listOf("Auto"), db.favoriteFolderDao().getAllFoldersOnce().map { it.name })
        val recent = db.recentDao().getRecent(10).first().single()
        assertEquals("uuid-2", recent.stationUuid)
        assertEquals(3, recent.playCount)
        assertEquals("Own", db.customStationDao().getByUuid("own-1")?.name)
        assertEquals("Cached", db.stationDao().getStationByUuid("uuid-3")?.name)
        val song = db.songHistoryDao().observeForStation("uuid-1", 10).first().single()
        assertEquals("ABBA - Waterloo", song.rawTitle)
        assertEquals(1_700_000_000_003L, song.playedAt)
    }

    @Test
    fun `migrated database starts with empty statistics that add up`() = runBlocking {
        createVersion6Database()
        val dao = openMigratedDatabase().listeningStatsDao()
        assertFalse(dao.observeHasData().first())

        dao.add(listOf(day(10, "a", "Old name", 1_000)), listOf(song(10, "ABBA", "Waterloo", 1)))
        dao.add(listOf(day(10, "a", "Old name", 500), day(10, "b", "B", 700)), listOf(song(10, "Abba", "Waterloo", 1)))
        dao.add(listOf(day(11, "a", "New name", 200)), listOf(song(11, "ABBA", "SOS", 1), song(11, "Queen", "Bad Guy", 1)))

        assertTrue(dao.observeHasData().first())
        assertEquals(mapOf(10L to 2_200L, 11L to 200L), dao.observeDayTotals(0, 20).first().associate { it.day to it.totalMs })
        assertEquals(
            listOf(Triple("a", "New name", 1_700L), Triple("b", "B", 700L)),
            dao.observeTopStations(0, 20, 5).first().map { Triple(it.stationUuid, it.stationName, it.totalMs) },
        )
        assertEquals("Waterloo" to 2, dao.observeTopSongs(0, 20, 5).first().first().let { it.title to it.totalPlays })
        assertEquals(listOf("ABBA" to 3, "Queen" to 1), dao.observeTopArtists(0, 20, 5).first().map { it.artist to it.totalPlays })

        // Bounds are inclusive, the limit applies.
        assertEquals(listOf("New name" to 200L), dao.observeTopStations(11, 11, 5).first().map { it.stationName to it.totalMs })
        assertEquals(1, dao.observeTopStations(0, 20, 1).first().size)
    }

    @Test
    fun `old days are merged per month and weekday, old songs deleted`() = runBlocking {
        createVersion6Database()
        val dao = openMigratedDatabase().listeningStatsDao()
        val firstMonday = LocalDate.of(2024, 1, 1).toEpochDay()
        val kept = LocalDate.of(2025, 6, 18).toEpochDay()
        dao.add(
            listOf(
                day(firstMonday, "a", "A", 1),
                day(firstMonday + 7, "a", "A", 10),
                day(firstMonday + 28, "a", "A", 100),
                day(firstMonday + 8, "a", "A", 1_000),
                day(kept, "a", "A", 10_000),
            ),
            listOf(song(firstMonday, "Old", "Song", 1), song(kept, "New", "Song", 1)),
        )

        // Repeating it must not change anything.
        repeat(2) { dao.compact(beforeDay = kept) }

        assertEquals(
            mapOf(firstMonday to 111L, firstMonday + 1 to 1_000L, kept to 10_000L),
            dao.observeDayTotals(Long.MIN_VALUE, Long.MAX_VALUE).first().associate { it.day to it.totalMs },
        )
        assertEquals(listOf("New"), dao.observeTopArtists(Long.MIN_VALUE, Long.MAX_VALUE, 5).first().map { it.artist })
    }

    @Test
    fun `deleteStation and clearAll`() = runBlocking {
        createVersion6Database()
        val db = openMigratedDatabase()
        val dao = db.listeningStatsDao()
        dao.add(listOf(day(10, "a", "A", 1), day(10, "b", "B", 2)), listOf(song(10, "ABBA", "SOS", 1)))

        dao.deleteStation("a")
        assertEquals(listOf("b"), dao.observeTopStations(0, 20, 5).first().map { it.stationUuid })

        dao.clearAll()
        assertFalse(dao.observeHasData().first())
        assertEquals(1, db.songHistoryDao().countAll())
    }

    private fun day(day: Long, uuid: String, name: String, ms: Long) = ListeningDayEntity(day, uuid, name, ms)

    private fun song(day: Long, artist: String, title: String, plays: Int) =
        ListeningSongEntity(day, artist.lowercase(), title.lowercase(), artist, title, plays)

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

    private fun createVersion6Database() {
        val file = context.getDatabasePath(DB_NAME)
        file.parentFile?.mkdirs()
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            VERSION_6_SCHEMA.forEach(db::execSQL)
            db.execSQL("INSERT INTO favorite_folders (id, name, sortOrder, createdAt) VALUES (1, 'Auto', 0, 1700000000000)")
            db.execSQL(
                "INSERT INTO favorites (stationUuid, stationName, streamUrl, addedAt, sortOrder, folderId) " +
                    "VALUES ('uuid-1', 'Station One', 'https://one.example/live', 1700000000000, 0, 1)",
            )
            db.execSQL(
                "INSERT INTO recent_stations (stationUuid, stationName, streamUrl, lastPlayedAt, playCount) " +
                    "VALUES ('uuid-2', 'Station Two', 'https://two.example/live', 1700000000002, 3)",
            )
            db.execSQL(
                "INSERT INTO custom_stations (uuid, name, streamUrl, addedAt) " +
                    "VALUES ('own-1', 'Own', 'https://own.example/live', 1700000000000)",
            )
            db.execSQL(
                "INSERT INTO stations (uuid, name, streamUrl, cachedAt) " +
                    "VALUES ('uuid-3', 'Cached', 'https://three.example/live', 1700000000000)",
            )
            db.execSQL(
                "INSERT INTO song_history (stationUuid, stationName, rawTitle, artist, title, playedAt) " +
                    "VALUES ('uuid-1', 'Station One', 'ABBA - Waterloo', 'ABBA', 'Waterloo', 1700000000003)",
            )
            db.version = 6
        } finally {
            db.close()
        }
    }

    private companion object {
        const val DB_NAME = "migration-6-7-test.db"

        /** createSql + setupQueries of `schemas/de.darksoon.radiowave.core.database.RadioWaveDatabase/6.json`. */
        val VERSION_6_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `stations` (`uuid` TEXT NOT NULL, `name` TEXT NOT NULL, `streamUrl` TEXT " +
                "NOT NULL, `homepageUrl` TEXT, `faviconUrl` TEXT, `country` TEXT, `countryCode` TEXT, `language` " +
                "TEXT, `tags` TEXT, `codec` TEXT, `bitrate` INTEGER, `cachedAt` INTEGER NOT NULL, PRIMARY " +
                "KEY(`uuid`))",
            "CREATE TABLE IF NOT EXISTS `favorites` (`stationUuid` TEXT NOT NULL, `stationName` TEXT NOT NULL, " +
                "`streamUrl` TEXT NOT NULL, `homepageUrl` TEXT, `faviconUrl` TEXT, `country` TEXT, `countryCode` " +
                "TEXT, `language` TEXT, `tags` TEXT, `codec` TEXT, `bitrate` INTEGER, `addedAt` INTEGER NOT NULL, " +
                "`sortOrder` INTEGER NOT NULL, `folderId` INTEGER, PRIMARY KEY(`stationUuid`))",
            "CREATE TABLE IF NOT EXISTS `recent_stations` (`stationUuid` TEXT NOT NULL, `stationName` TEXT NOT " +
                "NULL, `streamUrl` TEXT NOT NULL, `homepageUrl` TEXT, `faviconUrl` TEXT, `country` TEXT, " +
                "`countryCode` TEXT, `language` TEXT, `tags` TEXT, `codec` TEXT, `bitrate` INTEGER, `lastPlayedAt` " +
                "INTEGER NOT NULL, `playCount` INTEGER NOT NULL, PRIMARY KEY(`stationUuid`))",
            "CREATE TABLE IF NOT EXISTS `custom_stations` (`uuid` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                "`streamUrl` TEXT NOT NULL, `homepageUrl` TEXT, `faviconUrl` TEXT, `genre` TEXT, `country` TEXT, " +
                "`addedAt` INTEGER NOT NULL, PRIMARY KEY(`uuid`))",
            "CREATE TABLE IF NOT EXISTS `favorite_folders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, `sortOrder` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS `song_history` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`stationUuid` TEXT NOT NULL, `stationName` TEXT NOT NULL, `rawTitle` TEXT NOT NULL, `artist` TEXT, " +
                "`title` TEXT NOT NULL, `playedAt` INTEGER NOT NULL)",
            "CREATE INDEX IF NOT EXISTS `index_song_history_stationUuid_playedAt` ON `song_history` " +
                "(`stationUuid`, `playedAt`)",
            "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, " +
                "'fb9e9ff5b0466d243d327207c2fd60ee')",
        )
    }
}
