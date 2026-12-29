// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.database.entity.StationEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [de.darksoon.radiowave.core.database.dao.StationDao.findStations] on a real SQLite database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StationSearchQueryTest {

    private lateinit var database: RadioWaveDatabase

    @Before fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), RadioWaveDatabase::class.java)
            .build()
        // Stored last and at the end of the alphabet, like the last pages of the full directory.
        val filler = (1..600).map { station("z$it", "Zz Rock $it", "US", "rock", cachedAt = 10_000L + it) }
        database.stationDao().insertStations(
            filler + listOf(
                station("at", "Alpenrock", "AT", "classic rock,pop"),
                station("de", "Bayernrock", "DE", "Rock"),
                station("top", "Mega Rocksender", "FR", "rock"),
                station("exact", "Rock", "US", "rock"),
                station("pl", "Polskie", "PL", "polska"),
                station("ska", "Offbeat", "PL", "reggae,ska-punk"),
                station("hip", "Beats", "DE", "hip-hop"),
                station("none", "Ohne Genre", "AT", null),
            ),
        )
    }

    @After fun tearDown() = database.close()

    private fun station(uuid: String, name: String, code: String, tags: String?, cachedAt: Long = 1L) =
        StationEntity(uuid = uuid, name = name, streamUrl = "https://x.example/$uuid", countryCode = code, tags = tags, cachedAt = cachedAt)

    private fun find(
        name: String = "",
        country: String? = null,
        tag: String? = null,
        secondTag: String? = null,
        popular: List<String> = emptyList(),
        limit: Int = 3,
    ) = runBlocking {
        database.stationDao().findStations(name, country, tag, secondTag, null, popular, "DE", limit).map { it.uuid }
    }

    @Test fun `filters apply before the limit`() {
        assertEquals(listOf("at"), find(country = "at", tag = "rock"))
        assertEquals(listOf("at"), find(name = "rock", country = "AT"))
        assertEquals(listOf("at", "none"), find(country = "AT"))
    }

    @Test fun `popular stations and the own country come before the rest`() {
        assertEquals(listOf("top", "de", "at"), find(tag = "rock", popular = listOf("top")))
        assertEquals(listOf("exact", "top", "de"), find(name = "ROCK", popular = listOf("top")))
    }

    @Test fun `genres are whole words in every spelling`() {
        assertEquals(listOf("ska"), find(tag = "ska"))
        assertEquals(listOf("hip"), find(tag = "hip,hop", secondTag = "hiphop"))
    }
}
