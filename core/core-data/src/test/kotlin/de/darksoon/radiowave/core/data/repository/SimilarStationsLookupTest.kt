// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.data.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.policy.StationDirectoryBlocklist
import de.darksoon.radiowave.core.database.dao.StationDao
import de.darksoon.radiowave.core.database.entity.StationEntity
import de.darksoon.radiowave.core.model.SimilarStationsResult
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.network.RadioBrowserApi
import de.darksoon.radiowave.core.network.dto.RadioBrowserStation
import java.io.File
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SimilarStationsLookupTest {
    @get:Rule val tmp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = FakeSettings()
    private val requests = java.util.Collections.synchronizedList(mutableListOf<String>())
    private var directoryDown = false
    private var failingTag: String? = null
    private var nowMs = 1_000_000L

    private var byTag = mapOf<String, List<RadioBrowserStation>>()
    private var byCountry = mapOf<String, List<RadioBrowserStation>>()
    private var byName = mapOf<String, List<RadioBrowserStation>>()
    private var rows = listOf<StationEntity>()

    private val api = Proxy.newProxyInstance(
        RadioBrowserApi::class.java.classLoader,
        arrayOf(RadioBrowserApi::class.java),
    ) { _, method, args ->
        val term = args[0] as String
        requests += "${method.name}:$term"
        if (directoryDown || term == failingTag) throw IllegalStateException("Directory unreachable")
        when (method.name) {
            "searchByTag" -> byTag[term].orEmpty()
            "searchByCountry" -> byCountry[term].orEmpty()
            "searchByNameExact" -> byName[term].orEmpty()
            else -> error("Unexpected API call: ${method.name}")
        }
    } as RadioBrowserApi

    private val dao = Proxy.newProxyInstance(
        StationDao::class.java.classLoader,
        arrayOf(StationDao::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getStationByUuid" -> rows.firstOrNull { it.uuid == args[0] }
            "getStationsByTag" -> rows.filter { it.tags.orEmpty().contains(args[0] as String, ignoreCase = true) }
            "getStationsByCountryCode" -> rows.filter { it.countryCode.equals(args[0] as String, ignoreCase = true) }
            else -> error("Unexpected DAO operation: ${method.name}")
        }
    } as StationDao

    private val repository by lazy {
        OfflineFirstStationRepository(
            api,
            dao,
            StationMirrorRepository(api, dao, settings, context),
            TopStationsStore(File(tmp.root, "top_stations.txt")),
            settings,
        ).also { it.nowMs = { nowMs } }
    }

    private val source = Station(
        uuid = "src",
        name = "Jazz FM",
        streamUrl = "https://example.test/src",
        tags = listOf("radio", "jazz"),
        country = "Germany",
        countryCode = "DE",
    )

    private fun dto(
        uuid: String,
        tags: String = "jazz",
        countryCode: String? = null,
        url: String = "https://example.test/$uuid",
    ) = RadioBrowserStation(uuid = uuid, name = "Station $uuid", url = url, tags = tags, countryCode = countryCode)

    private fun row(uuid: String, tags: String, countryCode: String? = null) = StationEntity(
        uuid = uuid,
        name = "Row $uuid",
        streamUrl = "https://example.test/$uuid",
        tags = tags,
        countryCode = countryCode,
    )

    private fun SimilarStationsResult.uuids() =
        (this as SimilarStationsResult.Found).items.map { it.station.uuid }

    @Test fun `asks Radio Browser by telling tags and country`() = runTest {
        byTag = mapOf("jazz" to listOf(dto("far"), dto("src")))
        byCountry = mapOf("DE" to listOf(dto("near", countryCode = "DE"), dto("news", tags = "news", countryCode = "DE")))

        val result = repository.findSimilarStations(source)
        assertEquals(listOf("near", "far"), result.uuids())
        assertEquals(listOf("jazz"), (result as SimilarStationsResult.Found).matchedTags)
        assertEquals(setOf("searchByTag:jazz", "searchByCountry:DE"), requests.toSet())
    }

    @Test fun `never suggests adult stations`() = runTest {
        byTag = mapOf("jazz" to listOf(dto("far"), dto("adult", tags = "jazz,erotic")))
        assertEquals(listOf("far"), repository.findSimilarStations(source).uuids())
        assertEquals(listOf("far"), repository.getSimilarStations(source).map { it.uuid })
    }

    @Test fun `uses the local directory when the user enabled it`() = runTest {
        settings.data.value = AppSettingsState(stationMirrorEnabled = true, stationMirrorStationCount = 3)
        rows = listOf(row("local", "jazz"), row("other", "news", "DE"), row("src", "jazz", "DE"))

        assertEquals(listOf("local"), repository.findSimilarStations(source).uuids())
        assertTrue(requests.isEmpty())
    }

    @Test fun `an enabled but empty local directory falls back to Radio Browser`() = runTest {
        settings.data.value = AppSettingsState(stationMirrorEnabled = true)
        byTag = mapOf("jazz" to listOf(dto("a")))
        assertEquals(listOf("a"), repository.findSimilarStations(source).uuids())
    }

    @Test fun `blocked stations never appear`() = runTest {
        byTag = mapOf(
            "jazz" to listOf(
                dto(StationDirectoryBlocklist.blockedUuids.first()),
                dto("host", url = "https://live.alnour.com.lb/stream"),
                dto("ok"),
            ),
        )
        assertEquals(listOf("ok"), repository.findSimilarStations(source).uuids())
        assertEquals(listOf("ok"), repository.getSimilarStations(source).map { it.uuid })
    }

    @Test fun `insecure streams follow the setting`() = runTest {
        byTag = mapOf("jazz" to listOf(dto("plain", url = "HTTP://example.test/plain"), dto("safe")))
        assertEquals(setOf("plain", "safe"), repository.findSimilarStations(source).uuids().toSet())

        settings.data.value = AppSettingsState(showInsecureStreams = false)
        assertEquals(listOf("safe"), repository.findSimilarStations(source).uuids())
    }

    @Test fun `keeps a result for a while and can be cleared`() = runTest {
        byTag = mapOf("jazz" to listOf(dto("a")))
        repository.findSimilarStations(source)
        val perLookup = requests.size
        repository.findSimilarStations(source)
        // Home reuses the list of the player.
        assertEquals(listOf("a"), repository.getSimilarStations(source).map { it.uuid })
        assertEquals(perLookup, requests.size)

        nowMs += 11 * 60 * 1000L
        repository.findSimilarStations(source)
        assertEquals(2 * perLookup, requests.size)

        repository.clearSearchCache()
        repository.findSimilarStations(source)
        assertEquals(3 * perLookup, requests.size)
    }

    @Test fun `Home asks once where one answer is enough`() = runTest {
        val tagged = source.copy(tags = listOf("jazz", "swing", "bebop"))
        byTag = mapOf("jazz" to (1..20).map { dto("a$it") })
        assertEquals(20, repository.getSimilarStations(tagged).size)
        repository.getSimilarStations(tagged)
        assertEquals(listOf("searchByTag:jazz"), requests.toList())

        // The player wants the full list.
        repository.findSimilarStations(tagged)
        assertTrue("searchByCountry:DE" in requests)
    }

    @Test fun `Home asks at most two tags and the country as last resort`() = runTest {
        val tagged = source.copy(tags = listOf("jazz", "swing", "bebop"))
        byTag = mapOf("swing" to listOf(dto("a", tags = "swing")))
        assertEquals(listOf("a"), repository.getSimilarStations(tagged).map { it.uuid })
        assertEquals(listOf("searchByTag:jazz", "searchByTag:swing"), requests.toList())

        requests.clear()
        byTag = emptyMap()
        byCountry = mapOf("DE" to listOf(dto("near", tags = "news", countryCode = "DE")))
        repository.clearSearchCache()
        assertEquals(listOf("near"), repository.getSimilarStations(tagged).map { it.uuid })
        assertEquals(listOf("searchByTag:jazz", "searchByTag:swing", "searchByCountry:DE"), requests.toList())
    }

    @Test fun `Home does not look up missing details`() = runTest {
        val restored = Station(uuid = "src", name = "Jazz FM", streamUrl = "https://example.test/src")
        assertTrue(repository.getSimilarStations(restored).isEmpty())
        assertTrue(requests.isEmpty())
    }

    @Test fun `a failure is reported and not kept`() = runTest {
        byTag = mapOf("jazz" to listOf(dto("a")))
        directoryDown = true
        assertEquals(SimilarStationsResult.Unavailable, repository.findSimilarStations(source))
        directoryDown = false
        assertEquals(listOf("a"), repository.findSimilarStations(source).uuids())
    }

    @Test fun `one failed request does not spoil the others`() = runTest {
        failingTag = "jazz"
        byTag = mapOf("swing" to listOf(dto("a", tags = "swing")))
        val result = repository.findSimilarStations(source.copy(tags = listOf("jazz", "swing")))
        assertEquals(listOf("a"), result.uuids())
    }

    @Test fun `an own station without tags is no error and asks nobody`() = runTest {
        val own = Station(uuid = "custom-1", name = "My stream", streamUrl = "https://example.test/own", isCustom = true)
        assertEquals(SimilarStationsResult.NotEnoughInfo, repository.findSimilarStations(own))
        assertTrue(requests.isEmpty())
    }

    @Test fun `without a match by tag the country stands in`() = runTest {
        byCountry = mapOf("DE" to listOf(dto("near", tags = "news", countryCode = "DE")))
        val result = repository.findSimilarStations(source) as SimilarStationsResult.Found
        assertEquals(listOf("near"), result.uuids())
        assertTrue(result.matchedTags.isEmpty())
        assertEquals("Germany", result.matchedCountry)
        assertEquals("DE", result.matchedCountryCode)
    }

    @Test fun `nothing similar is a match without stations`() = runTest {
        assertEquals(SimilarStationsResult.NoMatch, repository.findSimilarStations(source))
    }

    @Test fun `a restored station gets its tags from the directory`() = runTest {
        val restored = Station(uuid = "src", name = "Jazz FM", streamUrl = "https://example.test/src")
        byTag = mapOf("jazz" to listOf(dto("a")))
        rows = listOf(row("src", "jazz", "DE"))
        assertEquals(listOf("a"), repository.findSimilarStations(restored).uuids())

        rows = emptyList()
        repository.clearSearchCache()
        byName = mapOf("Jazz FM" to listOf(dto("namesake", tags = "rock"), dto("src", tags = "jazz")))
        assertEquals(listOf("a"), repository.findSimilarStations(restored).uuids())
    }

    private class FakeSettings : SettingsRepository(ApplicationProvider.getApplicationContext()) {
        override val data = MutableStateFlow(AppSettingsState())
        override fun initialSnapshotBlocking() = data.value
    }
}
