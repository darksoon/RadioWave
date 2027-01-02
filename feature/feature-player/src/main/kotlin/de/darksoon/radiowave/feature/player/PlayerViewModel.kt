// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.darksoon.radiowave.core.data.repository.CoverArtRepository
import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.model.SimilarStationsResult
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The "similar stations" sheet of one source station. */
data class SimilarStationsUiState(
    val sourceStationUuid: String? = null,
    /** Null while loading, and before the sheet was opened for the station. */
    val result: SimilarStationsResult? = null,
)

@HiltViewModel
class PlayerViewModel @Inject constructor(
    private val coverArtRepository: CoverArtRepository,
    private val stationRepository: StationRepository,
) : ViewModel() {

    private val _coverArtUrl = MutableStateFlow<String?>(null)
    val coverArtUrl: StateFlow<String?> = _coverArtUrl.asStateFlow()

    private val _similarStations = MutableStateFlow(SimilarStationsUiState())
    val similarStations: StateFlow<SimilarStationsUiState> = _similarStations.asStateFlow()

    private var similarStationsJob: Job? = null

    private var coverArtSong: Pair<String?, String?>? = null

    suspend fun loadCoverArt(artist: String?, title: String?) {
        val song = artist to title
        // Never the previous song's cover next to the new title.
        if (song != coverArtSong) _coverArtUrl.value = null
        coverArtSong = song
        _coverArtUrl.value = coverArtRepository.fetchCoverArt(artist, title)
    }

    fun clearCoverArt() {
        _coverArtUrl.value = null
    }

    /**
     * Looks up suggestions for [station]; called when the user opens the sheet, never before.
     * Every opening asks the repository, which keeps results for a while and applies blocklist
     * and settings; suggestions already shown for the station stay visible meanwhile.
     */
    fun loadSimilarStations(station: Station) {
        val current = _similarStations.value
        val sameStation = current.sourceStationUuid == station.uuid
        if (sameStation && similarStationsJob?.isActive == true) return
        similarStationsJob?.cancel()
        // The previous station's list goes right away instead of showing stale picks.
        val shown = current.result.takeIf { sameStation && it is SimilarStationsResult.Found }
        _similarStations.value = SimilarStationsUiState(sourceStationUuid = station.uuid, result = shown)
        similarStationsJob = viewModelScope.launch {
            val result = stationRepository.findSimilarStations(station)
            _similarStations.value = SimilarStationsUiState(
                sourceStationUuid = station.uuid,
                // An older list is more use than an error.
                result = if (result == SimilarStationsResult.Unavailable && shown != null) shown else result,
            )
        }
    }
}
