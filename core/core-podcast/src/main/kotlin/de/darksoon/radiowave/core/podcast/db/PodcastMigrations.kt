// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Hand-written migrations of [PodcastDatabase]. Never destructive: subscriptions and listening
 * progress must survive every app update.
 */
object PodcastMigrations {

    /** 1 → 2: chapters on episodes, auto-download per podcast, the downloads table. */
    val MIGRATION_1_2: Migration = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `podcasts` ADD COLUMN `autoDownload` INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE `episodes` ADD COLUMN `chapters` TEXT")
            db.execSQL("ALTER TABLE `episodes` ADD COLUMN `chaptersUrl` TEXT")
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `episode_downloads` (" +
                    "`episodeId` INTEGER NOT NULL, `status` TEXT NOT NULL, `downloadedBytes` INTEGER NOT NULL, " +
                    "`totalBytes` INTEGER, `fileName` TEXT, `sourceUrl` TEXT NOT NULL, `validator` TEXT, " +
                    "`error` TEXT, `automatic` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, `generation` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`episodeId`), FOREIGN KEY(`episodeId`) REFERENCES `episodes`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
        }
    }

    /** 2 → 3: the list "Up next". */
    val MIGRATION_2_3: Migration = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `episode_queue` (" +
                    "`episodeId` INTEGER NOT NULL, `position` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`episodeId`), FOREIGN KEY(`episodeId`) REFERENCES `episodes`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
        }
    }

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3)
}
