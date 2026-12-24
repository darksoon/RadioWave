// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.search.groupStationVariants
import de.darksoon.radiowave.core.model.search.stationNameKey

/**
 * Finds the favourites a line stands for: its own streams and favourites that are another
 * stream of the same station, by the same strict rule that builds the lines. A favourite
 * that merely has the same name is never touched.
 */
internal class FavoriteIndex(favorites: List<Station> = emptyList()) {
    private val byId = favorites.associateBy { it.uuid }
    private val byName = favorites.groupBy(::stationNameKey)

    fun matching(row: StationRow): List<Station> {
        if (byId.isEmpty()) return emptyList()
        val rowIds = row.variants.mapTo(HashSet()) { it.uuid }
        val own = rowIds.mapNotNull { byId[it] }
        val sameName = byName[stationNameKey(row.station)].orEmpty().filterNot { it.uuid in rowIds }
        if (sameName.isEmpty()) return own
        val related = groupStationVariants(row.variants + sameName)
            .filter { group -> group.variants.any { it.uuid in rowIds } }
            .flatMap { it.variants }
            .mapNotNull { byId[it.uuid] }
        return (own + related).distinctBy { it.uuid }
    }
}
