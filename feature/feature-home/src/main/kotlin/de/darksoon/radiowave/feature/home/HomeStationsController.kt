// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import android.util.Log
import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.RecentRepository
import de.darksoon.radiowave.core.data.repository.StationRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update

/**
 * History, favorites and top stations for Home. The first two are on the device and never wait
 * for the station directory, so they show at once, also offline.
 */
internal class HomeStationsController(
    recentRepository: RecentRepository,
    favoriteRepository: FavoriteRepository,
    private val stationRepository: StationRepository,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private var topJob: Job? = null

    init {
        combine(
            recentRepository.getRecentStations(limit = MAX_RECENT),
            favoriteRepository.getFavorites(),
        ) { recent, favorites -> recent to favorites }
            .onEach { (recent, favorites) ->
                _state.update {
                    it.copy(
                        recentStations = recent,
                        favoriteStations = favorites.take(MAX_FAVORITES),
                        isLocalReady = true,
                    )
                }
            }
            .catch { error ->
                Log.w("RadioWave", "Home could not read history and favorites", error)
                _state.update { it.copy(isLocalReady = true, hasError = true) }
            }
            .launchIn(scope)
        loadTopStations(forceRefresh = false)
    }

    /** Asked for by the user: past the repository's cache once. */
    fun refresh() = loadTopStations(forceRefresh = true)

    private fun loadTopStations(forceRefresh: Boolean) {
        topJob?.cancel()
        topJob = stationRepository.getTopStations(forceRefresh = forceRefresh)
            .onStart { _state.update { it.copy(isLoading = true, isRefreshing = forceRefresh) } }
            .onEach { top ->
                _state.update {
                    it.copy(
                        topStations = top.take(MAX_TOP),
                        isLoading = false,
                        isRefreshing = false,
                        hasError = false,
                    )
                }
            }
            .catch { error ->
                Log.w("RadioWave", "Home could not load its stations", error)
                _state.update { it.copy(isLoading = false, isRefreshing = false, hasError = true) }
            }
            .launchIn(scope)
    }

    private companion object {
        const val MAX_RECENT = 10

        /** Home's favorites row; car mode shows the first six of them. */
        const val MAX_FAVORITES = 12
        const val MAX_TOP = 30
    }
}
