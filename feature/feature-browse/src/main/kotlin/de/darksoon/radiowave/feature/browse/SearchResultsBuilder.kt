// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import de.darksoon.radiowave.core.data.search.SearchCandidates
import de.darksoon.radiowave.core.data.search.SearchRequest
import de.darksoon.radiowave.core.model.CountryNames
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.search.SearchCategory
import de.darksoon.radiowave.core.model.search.StationGroup
import de.darksoon.radiowave.core.model.search.StationSearchRanker
import de.darksoon.radiowave.core.model.search.StationSearchRanker.Tier
import de.darksoon.radiowave.core.model.search.groupStationVariants
import de.darksoon.radiowave.core.model.search.hasTag
import de.darksoon.radiowave.core.model.search.highlightRanges
import de.darksoon.radiowave.core.model.voice.VoiceStationRanker.UserContext
import java.text.Collator
import java.util.Locale

internal data class RankingContext(
    val user: UserContext = UserContext.NONE,
    val favoriteIds: Set<String> = emptySet(),
    val recentIds: Set<String> = emptySet(),
    /** Language of the country names, for sorting by them. */
    val locale: Locale = Locale.getDefault(),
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
    similar: List<Station> = emptyList(),
    checkCancelled: () -> Unit = {},
): SearchResults {
    val matches = StationSearchRanker.rank(
        query = request.query,
        stations = candidates.stations,
        category = SearchCategory.of(request.query),
        user = context.user,
        recentIds = context.recentIds,
        popularIds = candidates.popularIds,
        checkCancelled = checkCancelled,
    )
    val ranked = matches.map { it.station }
    // An explicit choice is the primary order; the ranking then only breaks ties (stable sort).
    val sorted = when (sortOption) {
        SortOption.POPULARITY -> ranked
        SortOption.NAME -> ranked.sortedBy { it.name.lowercase() }
        SortOption.COUNTRY -> {
            // As shown: "Deutschland" under D, "Österreich" next to O.
            val collator = Collator.getInstance(context.locale)
            ranked.map { it to CountryNames.display(it.countryCode, it.country, context.locale) }
                .sortedWith(compareBy<Pair<Station, String?>, String?>(nullsLast(Comparator<String> { a, b -> collator.compare(a, b) })) { it.second })
                .map { it.first }
        }
    }

    val previousKeys = HashMap<String, String>()
    previous?.rows?.forEach { row -> row.variants.forEach { previousKeys[it.uuid] = row.key } }

    // A former line can fall apart into two stations; only one of them inherits its key.
    val usedKeys = HashSet<String>()
    var hidden = 0
    val rows = groupStationVariants(sorted, context.favoriteIds).mapNotNull { group ->
        val visible = group.visible(showInsecure)
        if (visible == null) {
            hidden++
            return@mapNotNull null
        }
        val variants = visible.variants
        StationRow(
            key = (variants.mapNotNull { previousKeys[it.uuid] } + variants.map { it.uuid }).firstOrNull { usedKeys.add(it) }
                ?: "${variants.first().uuid}+",
            station = visible.preferred,
            name = visible.displayName,
            highlights = highlightRanges(request.query, visible.displayName),
            variants = variants,
        )
    }

    // Ranked by fit, whatever the sort order. A hidden best match gets no suggestions.
    val best = matches.firstOrNull()?.takeIf { it.tier <= Tier.CONTAINS && request.query.isNotEmpty() }?.station
    val bestRow = rows.firstOrNull { row -> row.variants.any { it.uuid == best?.uuid } }
    val similarTo = bestRow?.takeIf { rows.size <= MAX_ROWS_FOR_SIMILAR }

    return SearchResults(
        request = request,
        rows = keepOrder(rows, previous?.rows.orEmpty()),
        similar = if (similarTo == null) emptyList() else similarRows(request, sorted, similar, showInsecure, context),
        // The stream entries of a station differ in their tags; take the best described one.
        similarTo = similarTo?.variants?.maxBy { it.tags.size },
        sortOption = sortOption,
        hiddenInsecure = hidden,
        limitReached = candidates.limitReached,
        generation = generation,
    )
}

/** [similar] within the filters of [request], without the stations found by the search itself. */
private fun similarRows(
    request: SearchRequest,
    found: List<Station>,
    similar: List<Station>,
    showInsecure: Boolean,
    context: RankingContext,
): List<StationRow> {
    val foundIds = found.mapTo(HashSet()) { it.uuid }
    val fitting = similar.filter { station ->
        (request.countryCode == null || station.countryCode.equals(request.countryCode, ignoreCase = true)) &&
            (request.tag?.let { station.hasTag(it) } ?: true)
    }
    // Grouped together with the found ones, so another stream of those is recognized, too.
    return groupStationVariants(found + fitting, context.favoriteIds)
        .filter { group -> group.variants.none { it.uuid in foundIds } }
        .mapNotNull { it.visible(showInsecure) }
        .take(MAX_SIMILAR)
        .map { group ->
            StationRow(
                key = group.preferred.uuid,
                station = group.preferred,
                name = group.displayName,
                variants = group.variants,
            )
        }
}

/** Without the streams the user does not want to see; null when none is left. */
private fun StationGroup.visible(showInsecure: Boolean): StationGroup? {
    val shown = if (showInsecure) variants else variants.filterNot { it.isInsecure() }
    return shown.firstOrNull()?.let { StationGroup(preferred = it, variants = shown) }
}

private const val MAX_ROWS_FOR_SIMILAR = 4
private const val MAX_SIMILAR = 8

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
