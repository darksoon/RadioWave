// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object DatabaseMigrations {
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                ALTER TABLE recent_stations ADD COLUMN stationName TEXT NOT NULL DEFAULT ''
                """.trimIndent(),
            )
            db.execSQL(
                """
                ALTER TABLE recent_stations ADD COLUMN streamUrl TEXT NOT NULL DEFAULT ''
                """.trimIndent(),
            )
            db.execSQL("ALTER TABLE recent_stations ADD COLUMN homepageUrl TEXT")
            db.execSQL("ALTER TABLE recent_stations ADD COLUMN faviconUrl TEXT")
            db.execSQL("ALTER TABLE recent_stations ADD COLUMN country TEXT")
            db.execSQL("ALTER TABLE recent_stations ADD COLUMN countryCode TEXT")
            db.execSQL("ALTER TABLE recent_stations ADD COLUMN language TEXT")
            db.execSQL("ALTER TABLE recent_stations ADD COLUMN tags TEXT")
            db.execSQL("ALTER TABLE recent_stations ADD COLUMN codec TEXT")
            db.execSQL("ALTER TABLE recent_stations ADD COLUMN bitrate INTEGER")
        }
    }

    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                ALTER TABLE favorites ADD COLUMN stationName TEXT NOT NULL DEFAULT ''
                """.trimIndent(),
            )
            db.execSQL(
                """
                ALTER TABLE favorites ADD COLUMN streamUrl TEXT NOT NULL DEFAULT ''
                """.trimIndent(),
            )
            db.execSQL("ALTER TABLE favorites ADD COLUMN homepageUrl TEXT")
            db.execSQL("ALTER TABLE favorites ADD COLUMN faviconUrl TEXT")
            db.execSQL("ALTER TABLE favorites ADD COLUMN country TEXT")
            db.execSQL("ALTER TABLE favorites ADD COLUMN countryCode TEXT")
            db.execSQL("ALTER TABLE favorites ADD COLUMN language TEXT")
            db.execSQL("ALTER TABLE favorites ADD COLUMN tags TEXT")
            db.execSQL("ALTER TABLE favorites ADD COLUMN codec TEXT")
            db.execSQL("ALTER TABLE favorites ADD COLUMN bitrate INTEGER")
        }
    }

    /**
     * Repairs rows created by [MIGRATION_1_2]/[MIGRATION_2_3]: those migrations added
     * `stationName`/`streamUrl` with `DEFAULT ''` instead of backfilling from the existing
     * `stations` cache table, so any favorite/recent that predated the v1->v2 / v2->v3 bump
     * silently lost its name and playable URL (renders as a blank card, plays nothing).
     *
     * This migration re-attempts the backfill from `stations` (best-effort — the cache row
     * may have expired since) and, for rows that still can't be repaired, removes them rather
     * than leaving permanently blank/unplayable ghost entries in Favorites/Recents.
     */
    val MIGRATION_3_4: Migration = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                UPDATE favorites
                SET stationName = (SELECT stations.name FROM stations WHERE stations.uuid = favorites.stationUuid),
                    streamUrl = (SELECT stations.streamUrl FROM stations WHERE stations.uuid = favorites.stationUuid)
                WHERE stationName = ''
                  AND EXISTS (
                      SELECT 1 FROM stations
                      WHERE stations.uuid = favorites.stationUuid AND stations.streamUrl != ''
                  )
                """.trimIndent(),
            )
            db.execSQL("DELETE FROM favorites WHERE stationName = '' OR streamUrl = ''")

            db.execSQL(
                """
                UPDATE recent_stations
                SET stationName = (SELECT stations.name FROM stations WHERE stations.uuid = recent_stations.stationUuid),
                    streamUrl = (SELECT stations.streamUrl FROM stations WHERE stations.uuid = recent_stations.stationUuid)
                WHERE stationName = ''
                  AND EXISTS (
                      SELECT 1 FROM stations
                      WHERE stations.uuid = recent_stations.stationUuid AND stations.streamUrl != ''
                  )
                """.trimIndent(),
            )
            db.execSQL("DELETE FROM recent_stations WHERE stationName = '' OR streamUrl = ''")
        }
    }

    /**
     * Favorite folders: a new `favorite_folders` table plus a nullable `favorites.folderId`.
     * Purely additive — every existing favorite keeps all its data and simply starts
     * without a folder (`folderId` NULL).
     */
    val MIGRATION_4_5: Migration = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `favorite_folders` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `name` TEXT NOT NULL,
                    `sortOrder` INTEGER NOT NULL,
                    `createdAt` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("ALTER TABLE favorites ADD COLUMN folderId INTEGER")
        }
    }

    /**
     * Song history ("Zuletzt gespielt"): a new `song_history` table with an index for the
     * per-station, newest-first queries. Purely additive — no existing table changes.
     */
    val MIGRATION_5_6: Migration = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `song_history` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `stationUuid` TEXT NOT NULL,
                    `stationName` TEXT NOT NULL,
                    `rawTitle` TEXT NOT NULL,
                    `artist` TEXT,
                    `title` TEXT NOT NULL,
                    `playedAt` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_song_history_stationUuid_playedAt` " +
                    "ON `song_history` (`stationUuid`, `playedAt`)",
            )
        }
    }

    /**
     * Listening statistics: `listening_days` (time per station and day) and `listening_songs`
     * (plays per song and day). Purely additive — no existing table changes.
     */
    val MIGRATION_6_7: Migration = object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `listening_days` (
                    `day` INTEGER NOT NULL,
                    `stationUuid` TEXT NOT NULL,
                    `stationName` TEXT NOT NULL,
                    `listenedMs` INTEGER NOT NULL,
                    PRIMARY KEY(`day`, `stationUuid`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `listening_songs` (
                    `day` INTEGER NOT NULL,
                    `artistKey` TEXT NOT NULL,
                    `titleKey` TEXT NOT NULL,
                    `artist` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `plays` INTEGER NOT NULL,
                    PRIMARY KEY(`day`, `artistKey`, `titleKey`)
                )
                """.trimIndent(),
            )
        }
    }
}
