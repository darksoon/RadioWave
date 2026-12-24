// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.database.entity.RecentEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [de.darksoon.radiowave.core.database.dao.RecentDao.getFrequent] on a real SQLite database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FrequentStationsQueryTest {

    private val database = Room
        .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), RadioWaveDatabase::class.java)
        .build()

    @After fun tearDown() = database.close()

    private fun heard(uuid: String, plays: Int, at: Long) =
        RecentEntity(stationUuid = uuid, stationName = uuid, streamUrl = "https://x.example/$uuid", lastPlayedAt = at, playCount = plays)

    @Test fun `most played first, without rare and long forgotten stations`() = runBlocking {
        val dao = database.recentDao()
        listOf(
            heard("rare", plays = 2, at = 900),
            heard("often", plays = 40, at = 500),
            heard("some-newer", plays = 5, at = 800),
            heard("some-older", plays = 5, at = 600),
            heard("forgotten", plays = 90, at = 100),
        ).forEach { dao.upsertRecent(it) }

        val expected = listOf("often", "some-newer", "some-older")
        assertEquals(expected, dao.getFrequent(minPlays = 3, sinceMs = 500, limit = 10).first().map { it.stationUuid })
        assertEquals(expected.take(2), dao.getFrequent(minPlays = 3, sinceMs = 500, limit = 2).first().map { it.stationUuid })
    }
}
