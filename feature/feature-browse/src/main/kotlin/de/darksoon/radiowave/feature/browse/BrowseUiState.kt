// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import de.darksoon.radiowave.core.data.search.SearchRequest
import de.darksoon.radiowave.core.model.Station

/** Sort order for browse search results. */
enum class SortOption {
    /** Best name match first, then popularity. */
    POPULARITY,
    NAME,
    COUNTRY,
}

/** One line of the list: a station with all its qualities. */
data class StationRow(
    /** Stays the same while results of one search are completed. */
    val key: String,
    /** The stream a tap starts. */
    val station: Station,
    val name: String,
    /** Parts of [name] that match the search text. */
    val highlights: List<IntRange> = emptyList(),
    /** All streams including [station]; more than one = several qualities. */
    val variants: List<Station> = listOf(station),
)

data class SearchResults(
    val request: SearchRequest,
    val rows: List<StationRow>,
    /** Suggestions below the results; not counted as matches. */
    val similar: List<StationRow> = emptyList(),
    /** Few results led by a real name match: the station to look up similar ones for. */
    val similarTo: Station? = null,
    val sortOption: SortOption = SortOption.POPULARITY,
    /** Stations left out because only unencrypted streams exist and the setting hides those. */
    val hiddenInsecure: Int = 0,
    /** The directory knows more matches than it delivered. */
    val limitReached: Boolean = false,
    /** Changes with every new search or sort order: the list then starts at the top. */
    val generation: Int = 0,
) {
    /**
     * For "more than …" when the directory cut its answer short: a round number below the
     * real one (151 → 150). Null = say the exact number.
     */
    val moreThan: Int?
        get() {
            val step = if (rows.size > 100) 50 else 10
            return ((rows.size - 1) / step * step).takeIf { limitReached && it > 0 }
        }
}

data class SearchState(
    /** Null = nothing searched, the start page is shown. Old results stay until new ones arrive. */
    val results: SearchResults? = null,
    val isLoading: Boolean = false,
    /** Only for an explicit pull to refresh. */
    val isRefreshing: Boolean = false,
    val sortOption: SortOption = SortOption.POPULARITY,
)
