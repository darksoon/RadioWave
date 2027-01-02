// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import de.darksoon.radiowave.core.database.dao.CustomStationDao
import de.darksoon.radiowave.core.database.dao.FavoriteDao
import de.darksoon.radiowave.core.database.dao.FavoriteFolderDao
import de.darksoon.radiowave.core.database.dao.ListeningStatsDao
import de.darksoon.radiowave.core.database.dao.RadioBackupDao
import de.darksoon.radiowave.core.database.dao.RecentDao
import de.darksoon.radiowave.core.database.dao.SongHistoryDao
import de.darksoon.radiowave.core.database.dao.StationDao
import de.darksoon.radiowave.core.database.entity.CustomStationEntity
import de.darksoon.radiowave.core.database.entity.FavoriteEntity
import de.darksoon.radiowave.core.database.entity.FavoriteFolderEntity
import de.darksoon.radiowave.core.database.entity.ListeningDayEntity
import de.darksoon.radiowave.core.database.entity.ListeningSongEntity
import de.darksoon.radiowave.core.database.entity.RecentEntity
import de.darksoon.radiowave.core.database.entity.SongHistoryEntity
import de.darksoon.radiowave.core.database.entity.StationEntity
import kotlin.random.Random

/**
 * Main database for RadioWave app.
 */
@Database(
    entities = [
        StationEntity::class,
        FavoriteEntity::class,
        RecentEntity::class,
        CustomStationEntity::class,
        FavoriteFolderEntity::class,
        SongHistoryEntity::class,
        ListeningDayEntity::class,
        ListeningSongEntity::class,
    ],
    version = 7,
    exportSchema = true,
)
abstract class RadioWaveDatabase : RoomDatabase() {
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

    abstract fun stationDao(): StationDao
    abstract fun favoriteDao(): FavoriteDao
    abstract fun recentDao(): RecentDao
    abstract fun customStationDao(): CustomStationDao
    abstract fun favoriteFolderDao(): FavoriteFolderDao
    abstract fun songHistoryDao(): SongHistoryDao
    abstract fun listeningStatsDao(): ListeningStatsDao
    abstract fun radioBackupDao(): RadioBackupDao
}

