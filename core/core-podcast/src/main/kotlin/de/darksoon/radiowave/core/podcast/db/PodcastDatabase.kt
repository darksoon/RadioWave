// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.db

import androidx.room.Database
import androidx.room.RoomDatabase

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
    abstract fun podcastDao(): PodcastDao
    abstract fun podcastBackupDao(): PodcastBackupDao

    companion object {
        const val NAME = "radiowave_podcasts.db"
    }
}
