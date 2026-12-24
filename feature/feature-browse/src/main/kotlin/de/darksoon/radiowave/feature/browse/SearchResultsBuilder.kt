// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import de.darksoon.radiowave.core.data.search.SearchCandidates
import de.darksoon.radiowave.core.data.search.SearchRequest
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.search.SearchCategory
import de.darksoon.radiowave.core.model.search.StationSearchRanker
import de.darksoon.radiowave.core.model.search.groupStationVariants
import de.darksoon.radiowave.core.model.search.highlightRanges
import de.darksoon.radiowave.core.model.voice.VoiceStationRanker.UserContext

internal data class RankingContext(
    val user: UserContext = UserContext.NONE,
    val favoriteIds: Set<String> = emptySet(),
    val recentIds: Set<String> = emptySet(),
)

/**
 * Ranks, sorts and groups [candidates] into the visible list. With [previous] (an earlier
 * answer to the same search) the lines already on screen keep their order; new ones are
 * inserted where they belong.
 */
internal fun buildSearchResults(
    request: SearchRequest,
    candidates: SearchCandidates,
    sortOption: SortOption,
    showInsecure: Boolean,
    context: RankingContext,
    generation: Int,
    previous: SearchResults? = null,
): SearchResults {
    val ranked = StationSearchRanker.rank(
        query = request.query,
        stations = candidates.stations,
        category = SearchCategory.of(request.query),
        user = context.user,
        recentIds = context.recentIds,
    ).map { it.station }
    // An explicit choice is the primary order; the ranking then only breaks ties (stable sort).
    val sorted = when (sortOption) {
        SortOption.POPULARITY -> ranked
        SortOption.NAME -> ranked.sortedBy { it.name.lowercase() }
        SortOption.COUNTRY -> ranked.sortedWith(
            compareBy<Station, String?>(nullsLast<String>()) { station -> station.country?.lowercase()?.ifBlank { null } },
        )
    }

    val previousKeys = HashMap<String, String>()
    previous?.rows?.forEach { row -> row.variants.forEach { previousKeys[it.uuid] = row.key } }

    var hidden = 0
    val rows = groupStationVariants(sorted, context.favoriteIds).mapNotNull { group ->
        val variants = if (showInsecure) group.variants else group.variants.filterNot { it.isInsecure() }
        if (variants.isEmpty()) {
            hidden++
            return@mapNotNull null
        }
        val visible = group.copy(preferred = variants.first(), variants = variants)
        StationRow(
            key = variants.firstNotNullOfOrNull { previousKeys[it.uuid] } ?: variants.first().uuid,
            station = visible.preferred,
            name = visible.displayName,
            highlights = highlightRanges(request.query, visible.displayName),
            variants = variants,
        )
    }.distinctBy { it.key }

    return SearchResults(
        request = request,
        rows = keepOrder(rows, previous?.rows.orEmpty()),
        sortOption = sortOption,
        hiddenInsecure = hidden,
        limitReached = candidates.limitReached,
        generation = generation,
    )
}

/** Puts the rows that were already visible back into their earlier order, on the places they take now. */
private fun keepOrder(rows: List<StationRow>, previous: List<StationRow>): List<StationRow> {
    if (previous.isEmpty()) return rows
    val byKey = rows.associateBy { it.key }
    val known = previous.mapNotNull { byKey[it.key] }.iterator()
    val previousKeys = previous.mapTo(HashSet()) { it.key }
    return rows.map { if (it.key in previousKeys) known.next() else it }
}

internal fun Station.isInsecure(): Boolean =
    streamUrl.startsWith("http://", ignoreCase = true)
