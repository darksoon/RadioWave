// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.favorites

import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.flow.first

/** A removed favorite with everything needed to put it back where it was. */
data class RemovedFavorite(
    val station: Station,
    /** Uuids of all favorites before the removal, in their order. */
    val order: List<String>,
    val folderId: Long?,
)

/** Undoes a removal; favorites added in the meantime stay, after the restored order. */
internal suspend fun FavoriteRepository.restore(removed: RemovedFavorite) {
    val uuid = removed.station.uuid
    val current = getFavorites().first().map { it.uuid }
    // Already back, e.g. added again in the player: the toggle would remove it.
    if (uuid in current) return
    toggleFavorite(removed.station)
    val present = current + uuid
    reorderFavorites(removed.order.filter { it in present } + current.filterNot { it in removed.order })
    if (removed.folderId != null) setFavoriteFolder(uuid, removed.folderId)
}
