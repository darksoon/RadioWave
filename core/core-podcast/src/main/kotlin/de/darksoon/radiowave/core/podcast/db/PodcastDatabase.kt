// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.db

import androidx.room.Database
import androidx.room.RoomDatabase

/**
 * Separate database for podcasts ("radiowave_podcasts.db"). Independent of
 * RadioWaveDatabase so its schema and migrations never collide with the radio data.
 */
@Database(
    entities = [
        PodcastEntity::class,
        EpisodeEntity::class,
        EpisodeStateEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class PodcastDatabase : RoomDatabase() {
    abstract fun podcastDao(): PodcastDao

    companion object {
        const val NAME = "radiowave_podcasts.db"
    }
}
