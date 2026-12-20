// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.voice

import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.voice.VoiceSearchRequest
import de.darksoon.radiowave.core.model.voice.VoiceSearchRequest.Focus
import de.darksoon.radiowave.core.model.voice.VoiceStationRanker.Source
import de.darksoon.radiowave.core.model.voice.VoiceStationRanker.UserContext
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class VoiceSearchResolverTest {

    private fun station(name: String, uuid: String = name.lowercase(), country: String = "DE", clicks: Int = 0, tags: List<String> = emptyList()) =
        Station(uuid = uuid, name = name, streamUrl = "https://stream.example/$uuid", countryCode = country, clickCount = clicks, tags = tags)

    private class FakeSources(
        var favorites: List<Station> = emptyList(),
        var recents: List<Station> = emptyList(),
        var custom: List<Station> = emptyList(),
        var last: Station? = null,
        var searchResults: Map<String, Flow<List<Station>>> = emptyMap(),
        var tagResults: Map<String, List<Station>> = emptyMap(),
        var tagFlows: Map<String, Flow<List<Station>>> = emptyMap(),
    ) : VoiceSearchResolver.Sources {
        val searchedFor = mutableListOf<String>()
        val tagsSearched = mutableListOf<String>()

        override suspend fun favorites() = favorites
        override suspend fun recents() = recents
        override suspend fun custom() = custom
        override suspend fun lastStation() = last
        override fun search(query: String): Flow<List<Station>> {
            searchedFor += query
            return searchResults[query] ?: flowOf(emptyList())
        }
        override fun byTag(tag: String): Flow<List<Station>> {
            tagsSearched += tag
            return tagFlows[tag] ?: flowOf(tagResults[tag].orEmpty())
        }
    }

    private val germany = UserContext(countryCode = "DE", languageNames = setOf("german"))

    private fun TestScope.resolver(sources: FakeSources, timeoutMs: Long = 1_000, budgetMs: Long = 5_000) =
        VoiceSearchResolver(sources, { germany }, timeoutMs, budgetMs, nowMs = { testScheduler.currentTime })

    private fun request(query: String, focus: Focus = Focus.UNSTRUCTURED, genre: String? = null) =
        VoiceSearchRequest(query = query, focus = focus, genre = genre)

    @Test
    fun `favourite is found without asking the directory`() = runTest {
        val sources = FakeSources(favorites = listOf(station("1LIVE"), station("SWR3")))
        val match = resolver(sources).resolve(request("eins live"))
        assertEquals("1LIVE", match?.station?.name)
        assertEquals(Source.FAVORITE, match?.source)
        assertTrue(sources.searchedFor.isEmpty())
    }

    @Test
    fun `recent and own stations come before the directory`() = runTest {
        val recent = FakeSources(recents = listOf(station("Radio Bob")))
        assertEquals(Source.RECENT, resolver(recent).resolve(request("Bob"))?.source)

        val own = FakeSources(custom = listOf(station("Mein Stream", uuid = "custom-1")))
        assertEquals(Source.CUSTOM, resolver(own).resolve(request("Mein Stream"))?.source)
    }

    @Test
    fun `directory is searched with all spellings and ranked`() = runTest {
        val sources = FakeSources(
            searchResults = mapOf(
                "1 live" to flowOf(listOf(station("1LIVE diggi", clicks = 80_000))),
                "1live" to flowOf(listOf(station("1LIVE", clicks = 900))),
            ),
        )
        val match = resolver(sources).resolve(request("eins live"))
        assertEquals("1LIVE", match?.station?.name)
        assertEquals(Source.DIRECTORY, match?.source)
        assertEquals(listOf("eins live", "1 live", "1live"), sources.searchedFor)
    }

    @Test
    fun `the directory's later, complete answer is used, not only the cache`() = runTest {
        val sources = FakeSources(
            searchResults = mapOf(
                "SWR3" to flow {
                    emit(listOf(station("SWR1")))
                    emit(listOf(station("SWR1"), station("SWR3")))
                },
            ),
        )
        assertEquals("SWR3", resolver(sources).resolve(request("SWR3"))?.station?.name)
    }

    @Test
    fun `a hanging directory is cut off and keeps what arrived`() = runTest {
        val sources = FakeSources(
            searchResults = mapOf(
                "SWR3" to flow {
                    emit(listOf(station("SWR3")))
                    awaitCancellation()
                },
            ),
        )
        assertEquals("SWR3", resolver(sources, timeoutMs = 500).resolve(request("SWR3"))?.station?.name)
    }

    @Test
    fun `a failing directory means not found, not a crash`() = runTest {
        val sources = FakeSources(
            searchResults = mapOf("SWR3" to flow { throw java.io.IOException("offline") }),
        )
        assertNull(resolver(sources).resolve(request("SWR3")))
    }

    @Test
    fun `empty request plays the last station`() = runTest {
        val last = station("WDR 2", uuid = "wdr2")
        val sources = FakeSources(last = last, recents = listOf(station("SWR3")))
        val match = resolver(sources).resolve(request(""))
        assertEquals("wdr2", match?.station?.uuid)
        assertEquals(Source.LAST_STATION, match?.source)
        assertTrue(sources.searchedFor.isEmpty())
    }

    @Test
    fun `empty request without history finds nothing`() = runTest {
        assertNull(resolver(FakeSources()).resolve(request("")))
    }

    @Test
    fun `genre focus picks a tagged favourite first`() = runTest {
        val sources = FakeSources(
            favorites = listOf(station("1LIVE", tags = listOf("pop")), station("Jazz Radio", tags = listOf("jazz"))),
            tagResults = mapOf("jazz" to listOf(station("Big Jazz", clicks = 99_999, tags = listOf("jazz")))),
        )
        val match = resolver(sources).resolve(request("", Focus.GENRE, genre = "Jazz"))
        assertEquals("Jazz Radio", match?.station?.name)
        assertEquals(Source.GENRE_LOCAL, match?.source)
        assertTrue(sources.tagsSearched.isEmpty())
    }

    @Test
    fun `genre focus falls back to the directory tag search`() = runTest {
        val sources = FakeSources(
            tagResults = mapOf(
                "techno" to listOf(
                    station("Techno UK", uuid = "uk", country = "GB", clicks = 1_000),
                    station("Techno DE", uuid = "de", country = "DE", clicks = 1_000),
                ),
            ),
        )
        val match = resolver(sources).resolve(request("Techno", Focus.GENRE))
        assertEquals("de", match?.station?.uuid)
        assertEquals(Source.GENRE_DIRECTORY, match?.source)
        assertEquals(listOf("techno"), sources.tagsSearched)
        assertTrue(sources.searchedFor.isEmpty())
    }

    @Test
    fun `free text that names no station is tried as a genre`() = runTest {
        val sources = FakeSources(
            tagResults = mapOf("schlager" to listOf(station("Radio Schlagerparadies", clicks = 5_000))),
        )
        val match = resolver(sources).resolve(request("Schlager"))
        assertEquals("Radio Schlagerparadies", match?.station?.name)
        assertEquals(Source.GENRE_DIRECTORY, match?.source)
    }

    @Test
    fun `a station request does not turn into a genre`() = runTest {
        val sources = FakeSources(tagResults = mapOf("schlager" to listOf(station("Radio Schlagerparadies"))))
        assertNull(resolver(sources).resolve(request("Schlager", Focus.STATION)))
    }

    @Test
    fun `an exact directory name beats a similar favourite`() = runTest {
        val sources = FakeSources(
            favorites = listOf(station("Deutschlandfunk Kultur", uuid = "fav-kultur")),
            searchResults = mapOf(
                "Deutschlandfunk" to flowOf(
                    listOf(station("Deutschlandfunk Kultur", uuid = "dir-kultur"), station("Deutschlandfunk", uuid = "dir-dlf")),
                ),
            ),
        )
        val match = resolver(sources).resolve(request("Deutschlandfunk"))
        assertEquals("dir-dlf", match?.station?.uuid)
        assertEquals(Source.DIRECTORY, match?.source)
    }

    @Test
    fun `SWR and WDR do not become the favourite SWR3 or WDR 2 when the directory knows them`() = runTest {
        val sources = FakeSources(
            favorites = listOf(station("SWR3"), station("WDR 2")),
            searchResults = mapOf(
                "SWR" to flowOf(listOf(station("SWR3", uuid = "dir-swr3"), station("SWR", uuid = "dir-swr"))),
                "WDR" to flowOf(listOf(station("WDR", uuid = "dir-wdr"))),
            ),
        )
        assertEquals("dir-swr", resolver(sources).resolve(request("SWR"))?.station?.uuid)
        assertEquals("dir-wdr", resolver(sources).resolve(request("WDR"))?.station?.uuid)
    }

    @Test
    fun `a similar favourite is used when the directory has no exact name or is offline`() = runTest {
        val sources = FakeSources(
            favorites = listOf(station("Deutschlandfunk Kultur", uuid = "fav-kultur")),
            searchResults = mapOf("Deutschlandfunk" to flow { throw java.io.IOException("offline") }),
        )
        val match = resolver(sources).resolve(request("Deutschlandfunk"))
        assertEquals("fav-kultur", match?.station?.uuid)
        assertEquals(Source.FAVORITE, match?.source)
        assertEquals(listOf("Deutschlandfunk"), sources.searchedFor)
    }

    @Test
    fun `directory search and genre fallback share one time budget`() = runTest {
        val sources = FakeSources(
            searchResults = mapOf("Schlager" to flow { awaitCancellation() }),
            tagFlows = mapOf(
                "schlager" to flow {
                    delay(1_000)
                    emit(listOf(station("Radio Schlagerparadies", clicks = 5_000)))
                },
            ),
        )
        val started = testScheduler.currentTime
        // The directory gets 4.5 s, leaving 0.5 s of the 5 s budget for the tag search.
        val match = resolver(sources, timeoutMs = 4_500, budgetMs = 5_000).resolve(request("Schlager"))
        assertNull(match)
        assertEquals(listOf("schlager"), sources.tagsSearched)
        assertTrue(testScheduler.currentTime - started <= 5_000)
    }

    @Test
    fun `the genre fallback still runs when time is left`() = runTest {
        val sources = FakeSources(
            searchResults = mapOf("Schlager" to flow { awaitCancellation() }),
            tagFlows = mapOf(
                "schlager" to flow {
                    delay(300)
                    emit(listOf(station("Radio Schlagerparadies", clicks = 5_000)))
                },
            ),
        )
        val match = resolver(sources, timeoutMs = 4_500, budgetMs = 5_000).resolve(request("Schlager"))
        assertEquals("Radio Schlagerparadies", match?.station?.name)
    }

    @Test
    fun `user context follows the locale in Radio Browser's spelling`() {
        val context = VoiceSearchResolver.userContextFor(Locale.GERMANY)
        assertEquals("DE", context.countryCode)
        assertTrue("german" in context.languageNames)
        assertTrue("deutsch" in context.languageNames)
    }
}
