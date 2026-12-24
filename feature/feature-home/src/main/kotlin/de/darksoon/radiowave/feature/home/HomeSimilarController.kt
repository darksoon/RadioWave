// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Suggestions on Home and the station they were made for. */
data class HomeSimilar(val source: Station? = null, val stations: List<Station> = emptyList())

/**
 * "Because you're listening to …" on Home. It loads without a tap of the user, so it goes easy
 * on Radio Browser: a list stays for [KEEP_MS] however often the station changes, and an empty
 * answer is not followed by the next question within [RETRY_MS].
 */
internal class HomeSimilarController(
    private val stationRepository: StationRepository,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val _state = MutableStateFlow(HomeSimilar())
    val state: StateFlow<HomeSimilar> = _state.asStateFlow()

    private var job: Job? = null
    private var lastAskedAtMs: Long? = null

    fun onStation(station: Station) {
        if (job?.isActive == true) return
        val current = _state.value
        val age = lastAskedAtMs?.let { nowMs() - it }
        val wait = if (current.stations.isEmpty()) RETRY_MS else KEEP_MS
        if (age != null && age < wait) return
        lastAskedAtMs = nowMs()
        job = scope.launch {
            val stations = stationRepository.getSimilarStations(station)
            // Nothing new (e.g. offline): the list so far is still better than none.
            if (stations.isNotEmpty()) _state.value = HomeSimilar(station, stations)
        }
    }

    companion object {
        const val KEEP_MS = 30 * 60_000L
        const val RETRY_MS = 2 * 60_000L
    }
}
