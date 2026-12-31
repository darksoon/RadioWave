// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.policy

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.data.repository.CustomStationRepositoryImpl
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.database.RadioWaveDatabase
import de.darksoon.radiowave.core.database.entity.CustomStationEntity
import de.darksoon.radiowave.core.database.entity.FavoriteEntity
import de.darksoon.radiowave.core.database.entity.RecentEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BlockedStationPurgerTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, RadioWaveDatabase::class.java).allowMainThreadQueries().build()
    private val purger = BlockedStationPurger(
        context,
        db.stationDao(),
        db.favoriteDao(),
        db.recentDao(),
        db.customStationDao(),
        db.songHistoryDao(),
        db.listeningStatsDao(),
        PurgerSettings(),
    )

    @After fun tearDown() = db.close()

    @Test
    fun `stored stations are removed by the full rule, not only by uuid`() = runTest {
        db.favoriteDao().addFavorite(FavoriteEntity("other-uuid", "Al-Nour", "https://example.test/a", countryCode = "LB"))
        db.favoriteDao().addFavorite(FavoriteEntity("by-stream", "Radio", "https://live.alnour.com.lb/radio"))
        db.recentDao().upsertRecent(RecentEntity("by-homepage", "Radio", "https://example.test/b", homepageUrl = "https://www.almanar.com.lb"))
        db.customStationDao().insertCustomStation(CustomStationEntity("custom-1", "Al-Aqsa Voice", "https://example.test/c"))

        purger.purge()

        assertEquals(emptyList<FavoriteEntity>(), db.favoriteDao().getAllFavorites().first())
        assertEquals(emptyList<RecentEntity>(), db.recentDao().getRecent().first())
        assertEquals(emptyList<CustomStationEntity>(), db.customStationDao().getAllCustomStations().first())
    }

    @Test
    fun `everything else stays as it is`() = runTest {
        val favorites = listOf(
            FavoriteEntity("f1", "Radio Nour", "https://example.test/nour", countryCode = "MA", addedAt = 2, sortOrder = 0),
            FavoriteEntity("f2", "Radio Bob", "https://example.test/bob", countryCode = "LB", addedAt = 1, sortOrder = 1),
        )
        // More than the default page of the history.
        val recents = (1..60).map { RecentEntity("r$it", "Radio $it", "https://example.test/$it", lastPlayedAt = 100L - it) }
        val own = CustomStationEntity("custom-1", "Al Nour", "https://example.test/own", addedAt = 1)
        favorites.forEach { db.favoriteDao().addFavorite(it) }
        recents.forEach { db.recentDao().upsertRecent(it) }
        db.recentDao().upsertRecent(RecentEntity("old", "Sawt al Aqsa", "https://example.test/x", lastPlayedAt = 0))
        db.customStationDao().insertCustomStation(own)

        purger.purge()

        assertEquals(favorites, db.favoriteDao().getAllFavorites().first())
        assertEquals(recents, db.recentDao().getRecent(limit = 100).first())
        assertEquals(listOf(own), db.customStationDao().getAllCustomStations().first())
    }

    @Test
    fun `own stations are filtered when read`() = runTest {
        db.customStationDao().insertCustomStation(CustomStationEntity("custom-1", "Al-Aqsa Voice", "https://example.test/c"))
        db.customStationDao().insertCustomStation(CustomStationEntity("custom-2", "Mine", "https://example.test/d"))
        assertEquals(listOf("Mine"), CustomStationRepositoryImpl(db.customStationDao()).getCustomStations().first().map { it.name })
    }
}

private class PurgerSettings : SettingsRepository(ApplicationProvider.getApplicationContext()) {
    override val data = MutableStateFlow(AppSettingsState())
    override fun initialSnapshotBlocking() = data.value
}
