// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import de.darksoon.radiowave.core.model.Station

data class HomeUiState(
    val recentStations: List<Station> = emptyList(),
    /** The first favorites in the user's order. */
    val favoriteStations: List<Station> = emptyList(),
    val topStations: List<Station> = emptyList(),
    /** History and favorites were read; they don't wait for the station directory. */
    val isLocalReady: Boolean = false,
    /** The top stations are being loaded. */
    val isLoading: Boolean = false,
    /** [isLoading] because the user pulled to refresh or tapped "Try again". */
    val isRefreshing: Boolean = false,
    val hasError: Boolean = false,
)

/**
 * The genre strip on Home: which genre tile is selected and its (deduplicated) stations.
 */
data class HomeGenreState(
    val selectedGenre: String = HomeGenreController.DEFAULT_GENRE,
    val stations: List<Station> = emptyList(),
    val isLoading: Boolean = true,
    val hasError: Boolean = false,
)
