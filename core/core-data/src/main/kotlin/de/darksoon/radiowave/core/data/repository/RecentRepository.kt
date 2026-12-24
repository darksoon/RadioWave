// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.flow.Flow

/**
 * Repository interface for recent stations.
 */
interface RecentRepository {
    fun getRecentStations(limit: Int = 50): Flow<List<Station>>

    /**
     * Stations started at least [MIN_FREQUENT_PLAYS] times and heard since [sinceMs], most often
     * started first. From the history on this device, so clearing it empties this list as well.
     */
    fun getFrequentStations(sinceMs: Long, limit: Int): Flow<List<Station>>

    suspend fun addRecentStation(station: Station)
    suspend fun clearHistory()

    companion object {
        const val MIN_FREQUENT_PLAYS = 3
    }
}

