// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.policy

import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.data.mapper.toDomain
import de.darksoon.radiowave.core.database.dao.CustomStationDao
import de.darksoon.radiowave.core.database.dao.FavoriteDao
import de.darksoon.radiowave.core.database.dao.ListeningStatsDao
import de.darksoon.radiowave.core.database.dao.RecentDao
import de.darksoon.radiowave.core.database.dao.SongHistoryDao
import de.darksoon.radiowave.core.database.dao.StationDao
import de.darksoon.radiowave.core.database.entity.FavoriteEntity
import de.darksoon.radiowave.core.database.entity.RecentEntity
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.StationShortcutIds
import android.content.Context
import androidx.core.content.pm.ShortcutManagerCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Removes blocked stations from data that reached users' devices BEFORE the blocklist
 * existed (or before it grew). By [StationDirectoryBlocklist.blockedUuids]: the cached
 * `stations` table, favorites, listening history, song history and listening statistics.
 * By the full rule as well, because these rows carry name, addresses and country and never
 * pass the directory read paths again: favorites, listening history and the user's own
 * stations. Runs on every app start — cheap deletes by UUID and three short lists.
 */
@Singleton
class BlockedStationPurger @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val stationDao: StationDao,
    private val favoriteDao: FavoriteDao,
    private val recentDao: RecentDao,
    private val customStationDao: CustomStationDao,
    private val songHistoryDao: SongHistoryDao,
    private val listeningStatsDao: ListeningStatsDao,
    private val settingsRepository: SettingsRepository,
) {

    suspend fun purge() {
        for (uuid in StationDirectoryBlocklist.blockedUuids) {
            runCatching {
                stationDao.deleteStation(uuid)
                favoriteDao.deleteByUuid(uuid)
                recentDao.deleteByUuid(uuid)
                songHistoryDao.deleteStation(uuid)
                listeningStatsDao.deleteStation(uuid)
            }.onFailure {
                android.util.Log.w("RadioWave", "Blocked-station purge failed: ${it.message}")
            }
        }
        purgeByRule("favorites") {
            favoriteDao.getAllFavorites().first()
                .filter { StationDirectoryBlocklist.isBlocked(it.asStation()) }
                .forEach { favoriteDao.deleteByUuid(it.stationUuid) }
        }
        purgeByRule("recent stations") {
            recentDao.getRecent(limit = Int.MAX_VALUE).first()
                .filter { StationDirectoryBlocklist.isBlocked(it.asStation()) }
                .forEach { recentDao.deleteByUuid(it.stationUuid) }
        }
        purgeByRule("own stations") {
            customStationDao.getAllCustomStations().first()
                .filter { StationDirectoryBlocklist.isBlocked(it.toDomain()) }
                .forEach { customStationDao.deleteByUuid(it.uuid) }
        }
        clearBlockedLastStation()
        disableBlockedShortcuts()
    }

    /** One unreadable table must not keep the others from being checked. */
    private suspend fun purgeByRule(what: String, purge: suspend () -> Unit) {
        try {
            purge()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("RadioWave", "Blocked-station check of $what failed: ${error.message}")
        }
    }

    // Only what the rule looks at, unchanged: no name clean-up.
    private fun FavoriteEntity.asStation() = Station(
        uuid = stationUuid,
        name = stationName,
        streamUrl = streamUrl,
        homepageUrl = homepageUrl,
        faviconUrl = faviconUrl,
        country = country,
        countryCode = countryCode,
    )

    private fun RecentEntity.asStation() = Station(
        uuid = stationUuid,
        name = stationName,
        streamUrl = streamUrl,
        homepageUrl = homepageUrl,
        faviconUrl = faviconUrl,
        country = country,
        countryCode = countryCode,
    )

    /**
     * Home-screen shortcuts (pinned or dynamic) carry their own copy of the station, so a
     * station blocked after the shortcut was made would stay one tap away. Full rule match
     * on the copy in the shortcut intent; pinned ones are disabled (only the user can
     * remove them), dynamic ones removed.
     */
    private fun disableBlockedShortcuts() {
        runCatching {
            val shortcuts = ShortcutManagerCompat.getShortcuts(
                context,
                ShortcutManagerCompat.FLAG_MATCH_PINNED or ShortcutManagerCompat.FLAG_MATCH_DYNAMIC,
            )
            val blockedIds = shortcuts.mapNotNull { shortcut ->
                val uuid = StationShortcutIds.stationUuid(shortcut.id) ?: return@mapNotNull null
                val intent = shortcut.intent
                val station = Station(
                    uuid = uuid,
                    name = intent.getStringExtra(StationShortcutIds.EXTRA_STATION_NAME).orEmpty(),
                    streamUrl = intent.getStringExtra(StationShortcutIds.EXTRA_STREAM_URL).orEmpty(),
                    faviconUrl = intent.getStringExtra(StationShortcutIds.EXTRA_FAVICON_URL),
                    homepageUrl = intent.getStringExtra(StationShortcutIds.EXTRA_HOMEPAGE_URL),
                    country = intent.getStringExtra(StationShortcutIds.EXTRA_COUNTRY),
                )
                shortcut.id.takeIf { uuid in StationDirectoryBlocklist.blockedUuids || StationDirectoryBlocklist.isBlocked(station) }
            }.distinct()
            if (blockedIds.isNotEmpty()) {
                ShortcutManagerCompat.removeDynamicShortcuts(context, blockedIds)
                ShortcutManagerCompat.disableShortcuts(context, blockedIds, null)
            }
        }.onFailure {
            android.util.Log.w("RadioWave", "Blocked-shortcut check failed: ${it.message}")
        }
    }

    /**
     * The "continue where you left off" restore (phone + Android Auto) rebuilds a
     * Station from DataStore, bypassing the directory read paths — so a blocked
     * station stored there pre-blocklist must be cleared too. Full rule match, not
     * just UUIDs, because the stored copy carries name/URLs/country.
     */
    private suspend fun clearBlockedLastStation() {
        runCatching {
            val settings = settingsRepository.data.first()
            val streamUrl = settings.lastStationStreamUrl ?: return
            val lastStation = Station(
                uuid = settings.lastStationUuid.orEmpty(),
                name = settings.lastStationName.orEmpty(),
                streamUrl = streamUrl,
                faviconUrl = settings.lastStationFaviconUrl,
                country = settings.lastStationCountry,
            )
            if (StationDirectoryBlocklist.isBlocked(lastStation)) {
                settingsRepository.setLastStation(
                    uuid = null,
                    name = null,
                    streamUrl = null,
                    faviconUrl = null,
                    country = null,
                )
            }
        }.onFailure {
            android.util.Log.w("RadioWave", "Blocked last-station check failed: ${it.message}")
        }
    }
}

