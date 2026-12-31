// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.data.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.policy.StationDirectoryBlocklist
import de.darksoon.radiowave.core.database.dao.StationDao
import de.darksoon.radiowave.core.database.entity.StationEntity
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.network.RadioBrowserApi
import de.darksoon.radiowave.core.network.dto.RadioBrowserStation
import java.io.File
import java.lang.reflect.Proxy
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineFirstStationRepositoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val rows = LinkedHashMap<String, StationEntity>()
    private var topDirectory = listOf("t1", "t2", "t3")
    private var directoryDown = false
    private var topRequests = 0
    private var searchRequests = 0
    private var exactNames = emptyList<RadioBrowserStation>()
    private var directoryHangs = false
    private var requestStarted = CompletableDeferred<Unit>()
    private var nowMs = 1_000_000L
    private lateinit var storeFile: File

    private val api = Proxy.newProxyInstance(RadioBrowserApi::class.java.classLoader, arrayOf(RadioBrowserApi::class.java)) { _, method, args ->
        if (directoryHangs) return@newProxyInstance hang(args)
        if (method.name == "search") {
            searchRequests++
            if (directoryDown) throw IllegalStateException("Directory unreachable")
            return@newProxyInstance listOf(
                RadioBrowserStation(uuid = "s1", name = "Radio ${args[0]}", url = "https://example.test/s1", countryCode = "DE"),
            )
        }
        if (method.name == "searchByNameExact") {
            if (directoryDown) throw IllegalStateException("Directory unreachable")
            return@newProxyInstance exactNames
        }
        check(method.name == "getTopStations") { "Unexpected API call: ${method.name}" }
        topRequests++
        if (directoryDown) throw IllegalStateException("Directory unreachable")
        topDirectory.map { RadioBrowserStation(uuid = it, name = "Radio $it", url = "https://example.test/$it") }
    } as RadioBrowserApi

    @Suppress("UNCHECKED_CAST")
    private val dao = Proxy.newProxyInstance(StationDao::class.java.classLoader, arrayOf(StationDao::class.java)) { _, method, args ->
        when (method.name) {
            "insertStations" -> {
                (args[0] as List<StationEntity>).forEach { rows[it.uuid] = it.copy(cachedAt = nowMs++) }
                Unit
            }
            // Deliberately unordered, like SQL IN () — the repository must restore the ranking.
            "getStationsByUuids" -> (args[0] as List<String>).mapNotNull { rows[it] }.reversed()
            "getStationsByExactName" -> rows.values.filter { it.name.equals(args[0] as String, ignoreCase = true) }
            "findStations" -> rows.values.take(args.last { it is Int } as Int)
            "getNameIndex" -> emptyList<Any>()
            "getLatestStations" -> rows.values.sortedByDescending { it.cachedAt }.take(args[0] as Int)
            else -> error("Unexpected DAO operation: ${method.name}")
        }
    } as StationDao

    /** Behaves like a request in flight: suspends until the caller is cancelled. */
    @Suppress("UNCHECKED_CAST")
    private fun hang(args: Array<Any?>): Any? {
        val request: suspend () -> Any? = {
            requestStarted.complete(Unit)
            awaitCancellation()
        }
        return request.startCoroutineUninterceptedOrReturn(args.last() as Continuation<Any?>)
    }

    @Before fun setUp() {
        storeFile = File(tmp.root, "top_stations.txt")
    }

    /** A fresh repository = a fresh process: empty in-memory caches, same disk state. */
    private fun repository() = OfflineFirstStationRepository(
        api,
        dao,
        StationMirrorRepository(api, dao, IdleSettings(), context),
        TopStationsStore(storeFile),
        IdleSettings(),
    ).also { it.nowMs = { nowMs } }

    private suspend fun OfflineFirstStationRepository.top(force: Boolean = false): List<String> =
        getTopStations(force).toList().last().map(Station::uuid)

    private fun cacheMirrorPage(vararg uuids: String) {
        uuids.forEach { rows[it] = StationEntity(uuid = it, name = "Mirror $it", streamUrl = "https://example.test/$it", cachedAt = nowMs++) }
    }

    @Test fun `offline top list keeps the last fetched ranking after a mirror import`() = runTest {
        assertEquals(listOf("t1", "t2", "t3"), repository().top())
        // A later mirror sync writes newer rows; they must not become "Top".
        cacheMirrorPage("m1", "m2", "m3")

        directoryDown = true
        val offline = repository().getTopStations().toList()
        assertEquals(listOf("t1", "t2", "t3"), offline.first().map(Station::uuid))
        assertEquals(listOf("t1", "t2", "t3"), offline.last().map(Station::uuid))
    }

    @Test fun `a newer top list replaces the stored ranking`() = runTest {
        repository().top()
        topDirectory = listOf("t3", "t9", "t1")
        // Online the fresh ranking leads; older entries may trail after it.
        assertEquals(listOf("t3", "t9", "t1"), repository().top().take(3))

        directoryDown = true
        assertEquals(listOf("t3", "t9", "t1"), repository().top())
        assertEquals(listOf("t3", "t9", "t1"), storeFile.readLines())
    }

    @Test fun `stored top stations are blocklist scrubbed`() = runTest {
        val blocked = StationDirectoryBlocklist.blockedUuids.first()
        cacheMirrorPage("t1", blocked, "t2")
        TopStationsStore(storeFile).write(listOf("t1", blocked, "t2"))

        directoryDown = true
        assertEquals(listOf("t1", "t2"), repository().top())
    }

    @Test fun `without a stored top list the latest cached stations stand in`() = runTest {
        cacheMirrorPage("m1", "m2")
        directoryDown = true
        assertEquals(listOf("m2", "m1"), repository().top())
    }

    @Test fun `plain loads within the ttl stay on the cache`() = runTest {
        val repo = repository()
        repo.top()
        nowMs += 20 * 60 * 1000L
        repo.top()
        assertEquals(1, topRequests)
    }

    @Test fun `forced refresh bypasses the ttl but not within a few seconds`() = runTest {
        val repo = repository()
        repo.top()
        repo.top(force = true)
        assertEquals("repeated pull right after a fetch reuses it", 1, topRequests)

        nowMs += 11_000L
        topDirectory = listOf("t4", "t5")
        assertEquals(listOf("t4", "t5"), repo.top(force = true).take(2))
        assertEquals(2, topRequests)
    }

    @Test fun `forced refresh falls back to cached data when the directory fails`() = runTest {
        val repo = repository()
        repo.top()
        nowMs += 11_000L
        directoryDown = true
        assertEquals(listOf("t1", "t2", "t3"), repo.top(force = true))
        assertEquals(2, topRequests)
    }

    @Test fun `cancelled requests do not mark the directory as unreachable`() = runTest {
        directoryHangs = true
        val repo = repository()
        val requests = listOf<suspend () -> Unit>(
            { repo.searchStations("ha").collect() },
            { repo.findInDirectory(DirectoryQuery("ha")) },
            { repo.getTopStations().collect() },
            { repo.getStationsByTag("rock").collect() },
            { repo.getTags().collect() },
            { repo.getCountries().collect() },
            { repo.findSimilarStations(Station(uuid = "s", name = "S", streamUrl = "https://example.test/s", tags = listOf("jazz"), countryCode = "DE")) },
            { repo.registerClick("s") },
        )
        for (request in requests) {
            requestStarted = CompletableDeferred()
            var continued = false
            val job = launch {
                request()
                continued = true
            }
            requestStarted.await()
            job.cancelAndJoin()
            assertFalse("the cancellation was swallowed", continued)
            assertTrue(repo.directoryAvailable.value)
        }
    }

    @Test fun `a failed search marks the directory as unreachable until the next success`() = runTest {
        val repo = repository()
        directoryDown = true
        assertTrue(repo.findInDirectory(DirectoryQuery("hardbase")).failed)
        assertFalse(repo.directoryAvailable.value)

        directoryDown = false
        val answer = repo.findInDirectory(DirectoryQuery("hardbase"))
        assertFalse(answer.failed)
        assertEquals(listOf("Radio hardbase"), answer.stations.map(Station::name))
        assertTrue(repo.directoryAvailable.value)
    }

    @Test fun `repeated searches are answered from memory, per filter`() = runTest {
        val repo = repository()
        repo.findInDirectory(DirectoryQuery("hardbase"))
        repo.findInDirectory(DirectoryQuery(" HardBase "))
        assertEquals(1, searchRequests)
        repo.findInDirectory(DirectoryQuery("hardbase", countryCode = "DE"))
        assertEquals(2, searchRequests)
    }

    @Test fun `stored stations keep to the filters and tell when there are more`() = runTest {
        repeat(300) { rows["r$it"] = StationEntity(uuid = "r$it", name = "Rock $it", streamUrl = "https://example.test/$it", tags = "rock", countryCode = "DE") }
        TopStationsStore(storeFile).write(listOf("r7"))
        val many = repository().findCached(DirectoryQuery(tag = "rock"))
        assertTrue(many.limitReached)
        assertEquals(setOf("r7"), many.popularIds)
        assertEquals(many.stations.size, many.stations.map(Station::uuid).toSet().size)

        rows.keys.retainAll(setOf("r1", "r2"))
        val few = repository().findCached(DirectoryQuery("rock", countryCode = "DE"))
        assertFalse(few.limitReached)
        assertEquals(listOf("r1", "r2"), few.stations.map(Station::uuid))
        assertEquals(emptyList<Station>(), repository().findCached(DirectoryQuery("rock", countryCode = "AT")).stations)
        assertEquals(emptyList<Station>(), repository().findCached(DirectoryQuery()).stations)
    }

    @Test fun `adult stations are in no list but found by name`() = runTest {
        topDirectory = listOf("t1", "porno", "t2")
        assertEquals(listOf("t1", "t2"), repository().top())
        // Stored by an earlier version, whose list still contains it.
        cacheMirrorPage("porno")
        TopStationsStore(storeFile).write(listOf("porno", "t2"))
        directoryDown = true
        assertEquals(listOf("t2"), repository().top())

        rows.clear()
        rows["ok"] = StationEntity(uuid = "ok", name = "Night Lounge", streamUrl = "https://example.test/ok", tags = "lounge", countryCode = "DE")
        rows["xx"] = StationEntity(uuid = "xx", name = "Night Radio", streamUrl = "https://example.test/xx", tags = "lounge,erotic", countryCode = "DE")
        suspend fun find(query: DirectoryQuery) = repository().findCached(query).stations.map(Station::uuid)
        assertEquals(listOf("ok"), find(DirectoryQuery(tag = "lounge")))
        assertEquals(listOf("ok"), find(DirectoryQuery(countryCode = "DE")))
        assertEquals(listOf("ok", "xx"), find(DirectoryQuery("night", tag = "lounge")))
        assertEquals(listOf("xx"), find(DirectoryQuery(tag = "erotic")))
    }

    @Test fun `other streams of a station never include a namesake`() = runTest {
        fun kiss(uuid: String, state: String, stream: String) = StationEntity(
            uuid = uuid, name = "96.1 KISS FM", streamUrl = "https://stream.revma.ihrhls.com/$stream",
            homepageUrl = "https://$state.iheart.com/", countryCode = "US",
        )
        val stored = listOf(kiss("pa", "961kiss", "zc2021"), kiss("ne", "961kissonline", "zc1333"), kiss("pa2", "961kiss", "zc2021-hd"))
        stored.forEach { rows[it.uuid] = it }
        exactNames = stored.map {
            RadioBrowserStation(uuid = it.uuid, name = it.name, url = it.streamUrl, homepage = it.homepageUrl, countryCode = "US")
        }
        // A favourite whose stream address is outdated and one without a country.
        val favourite = Station(uuid = "pa", name = "96.1 KISS FM", streamUrl = "https://old.example/kiss", countryCode = "US")
        for (station in listOf(favourite, favourite.copy(countryCode = null))) {
            for (variants in listOf(repository().getCachedStationVariants(station), repository().getStationVariants(station))) {
                assertEquals(
                    listOf("https://old.example/kiss", "https://stream.revma.ihrhls.com/zc2021", "https://stream.revma.ihrhls.com/zc2021-hd"),
                    variants.map(Station::streamUrl),
                )
                assertEquals("the stored stream stays first", station, variants.first())
            }
        }
        // Nothing provable: only the stored stream.
        val unknown = favourite.copy(uuid = "unknown")
        assertEquals(listOf(unknown), repository().getCachedStationVariants(unknown))
        assertEquals(listOf(unknown), repository().getStationVariants(unknown))
        assertEquals(listOf(unknown), repository().findStationVariants(unknown))
        // No answer is not the same as no other streams.
        directoryDown = true
        assertEquals(null, repository().findStationVariants(unknown))
        assertEquals(listOf(unknown), repository().getStationVariants(unknown))
    }

    @Test fun `top list store survives a restart and drops duplicates`() = runTest {
        TopStationsStore(storeFile).write(listOf("a", "b", "a", " ", "c"))
        assertEquals(listOf("a", "b", "c"), TopStationsStore(storeFile).read())
        assertEquals(emptyList<String>(), TopStationsStore(File(tmp.root, "missing.txt")).read())
    }
}

private class IdleSettings : SettingsRepository(ApplicationProvider.getApplicationContext()) {
    override val data = MutableStateFlow(AppSettingsState())
    override fun initialSnapshotBlocking() = data.value
}
