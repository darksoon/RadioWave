// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.db

import androidx.room.Database
import androidx.room.RoomDatabase
import kotlin.random.Random

/**
 * Separate database for podcasts ("radiowave_podcasts.db"). Independent of
 * RadioWaveDatabase so its schema and migrations never collide with the radio data.
 *
 * Version 2: downloads ([EpisodeDownloadEntity]), chapters on episodes and the per-podcast
 * auto-download switch — see [PodcastMigrations.MIGRATION_1_2].
 * Version 3: "Up next" ([QueuedEpisodeEntity]) — see [PodcastMigrations.MIGRATION_2_3].
 */
@Database(
    entities = [
        PodcastEntity::class,
        EpisodeEntity::class,
        EpisodeStateEntity::class,
        EpisodeDownloadEntity::class,
        QueuedEpisodeEntity::class,
    ],
    version = 3,
    exportSchema = true,
)
abstract class PodcastDatabase : RoomDatabase() {
    /**
     * A number that stays the same as long as this database exists. A damaged one that was started
     * anew is empty, which must not look as if the user had deleted everything.
     */
    fun syncMark(): Int {
        val db = openHelper.writableDatabase
        fun read() = db.query("PRAGMA application_id").use { if (it.moveToFirst()) it.getInt(0) else 0 }
        // In the header of the database file; unused by Android and Room.
        if (read() == 0) db.execSQL("PRAGMA application_id = ${Random.nextInt(1, Int.MAX_VALUE)}")
        return read()
    }

    abstract fun podcastDao(): PodcastDao
    abstract fun podcastBackupDao(): PodcastBackupDao

    companion object {
        const val NAME = "radiowave_podcasts.db"
    }
}
