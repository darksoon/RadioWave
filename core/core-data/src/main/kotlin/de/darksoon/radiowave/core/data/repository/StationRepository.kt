// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import de.darksoon.radiowave.core.model.Country
import de.darksoon.radiowave.core.model.Genre
import de.darksoon.radiowave.core.model.SimilarStationsResult
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.flow.Flow

/**
 * Repository interface for station operations.
 */
interface StationRepository {
    fun searchStations(query: String): Flow<List<Station>>
    fun getTopStations(): Flow<List<Station>>
    fun getStationsByCountry(countryCode: String): Flow<List<Station>>
    fun getStationsByTag(tag: String): Flow<List<Station>>

    // Explicit user refresh (pull-to-refresh): skips the in-memory TTL cache once,
    // still falling back to cached data when the directory fails. The defaults
    // keep simple implementations (test fakes) source-compatible.
    fun searchStations(query: String, forceRefresh: Boolean): Flow<List<Station>> = searchStations(query)
    fun getTopStations(forceRefresh: Boolean): Flow<List<Station>> = getTopStations()
    fun getStationsByCountry(countryCode: String, forceRefresh: Boolean): Flow<List<Station>> =
        getStationsByCountry(countryCode)
    fun getStationsByTag(tag: String, forceRefresh: Boolean): Flow<List<Station>> = getStationsByTag(tag)

    /** Stations on the device that match [query]: typo-tolerant names, no network. */
    suspend fun findCached(query: DirectoryQuery): DirectoryAnswer = DirectoryAnswer(emptyList())

    /** One directory request (or its recent answer from memory) for [query]. */
    suspend fun findInDirectory(query: DirectoryQuery, forceRefresh: Boolean = false): DirectoryAnswer =
        DirectoryAnswer(emptyList())

    /** [station] first, then other streams of the same station, never of a namesake. */
    suspend fun getStationVariants(station: Station): List<Station>
    /** Same, but null when the directory did not answer. */
    suspend fun findStationVariants(station: Station): List<Station>? = getStationVariants(station)
    /** Same, from the device only: playback must not wait for a directory request. */
    suspend fun getCachedStationVariants(station: Station): List<Station> = listOf(station)
    suspend fun getSimilarStations(station: Station): List<Station>
    /** Ranked suggestions, or why there are none. The default keeps test fakes source-compatible. */
    suspend fun findSimilarStations(station: Station): SimilarStationsResult = SimilarStationsResult.NoMatch
    fun getTags(): Flow<List<Genre>>
    fun getCountries(): Flow<List<Country>>
    suspend fun registerClick(stationUuid: String)
}

/** Search criteria; all given ones must match. */
data class DirectoryQuery(
    val name: String = "",
    val countryCode: String? = null,
    val tag: String? = null,
    val limit: Int = DEFAULT_LIMIT,
    /** Only on the device: also look for similar names, which reads through all of them. */
    val typoTolerant: Boolean = true,
) {
    companion object {
        const val DEFAULT_LIMIT = 100
    }
}

data class DirectoryAnswer(
    val stations: List<Station>,
    /** The directory did not answer; [stations] is an older answer or empty. */
    val failed: Boolean = false,
    /** There are more matches than were requested. */
    val limitReached: Boolean = false,
    /** Stations of the last top list, for stored stations, which have no click count. */
    val popularIds: Set<String> = emptySet(),
)
