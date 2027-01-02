// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import de.darksoon.radiowave.core.model.FavoriteFolder
import de.darksoon.radiowave.core.podcast.backup.BackupEpisodeRef

/**
 * State after the last sync. Two documents, since a device may hold less than the box: an entry it
 * can't store (not allowed, no room) is missing in [local], and that must not look like "deleted".
 */
data class SyncBase(val local: SyncDocument, val remote: SyncDocument)

/**
 * Three-way merge. What changed here and what changed in the box since [SyncBase] is combined;
 * clocks only decide between two changes of the same episode or song. Rules for two changes of one
 * entry: a change beats a deletion, and otherwise this device wins, because it syncs last. Without
 * a base (device just joined) nothing counts as deleted, and the box wins.
 */
object SyncMerge {
    const val MAX_EPISODES = 4_000
    const val MAX_SONGS = 2_000
    const val MAX_UP_NEXT = 500

    fun merge(base: SyncBase?, local: SyncDocument, remote: SyncDocument): SyncDocument {
        val baseLocal = base?.local ?: SyncDocument()
        val baseRemote = base?.remote ?: SyncDocument()
        val localWins = base != null

        val favorites = keyed(baseLocal.favorites, local.favorites, baseRemote.favorites, remote.favorites, { it.station.uuid }) { bl, l, br, r ->
            SyncFavorite(
                station = pick(bl?.station, l.station, br?.station, r.station, localWins),
                folder = pick(bl?.folder, l.folder, br?.folder, r.folder, localWins),
            )
        }
        val favoriteOrder = order(baseLocal.favorites.ids(), local.favorites.ids(), baseRemote.favorites.ids(), remote.favorites.ids(), favorites.keys, localWins)
        val sortedFavorites = favoriteOrder.map(favorites::getValue)

        val podcasts = keyed(
            // Title and pictures come from the feed: every device has its own, only following counts.
            baseLocal.podcasts.map { it.feedUrl }, local.podcasts.map { it.feedUrl },
            baseRemote.podcasts.map { it.feedUrl }, remote.podcasts.map { it.feedUrl }, { it },
        ) { _, l, _, _ -> l }.keys
        val podcastDetails = (local.podcasts + remote.podcasts).associateBy { it.feedUrl }

        val queued = keyed(baseLocal.upNext, local.upNext, baseRemote.upNext, remote.upNext, { it }) { _, l, _, _ -> l }.keys
        val queueOrder = order(baseLocal.upNext, local.upNext, baseRemote.upNext, remote.upNext, queued, localWins)
        val episodes = episodes(baseLocal, local, baseRemote, remote).filterKeys { it.feedUrl in podcasts }
        val upNext = queueOrder.filter { it in episodes }.take(MAX_UP_NEXT)

        val songs = keyed(baseLocal.songs, local.songs, baseRemote.songs, remote.songs, { it.id }) { _, l, _, r -> if (r.savedAt > l.savedAt) r else l }

        return SyncDocument(
            folders = folders(baseLocal, local, baseRemote, remote, sortedFavorites, localWins),
            favorites = sortedFavorites,
            customStations = keyed(
                baseLocal.customStations, local.customStations, baseRemote.customStations, remote.customStations, { it.uuid },
            ) { bl, l, br, r -> pick(bl, l, br, r, localWins) }.values.sortedWith(compareByDescending<de.darksoon.radiowave.core.model.Station> { it.addedAt }.thenBy { it.uuid }),
            songs = songs.values.sortedWith(compareByDescending<de.darksoon.radiowave.core.model.SavedTrack> { it.savedAt }.thenBy { it.id }).take(MAX_SONGS),
            podcasts = podcasts.sorted().map(podcastDetails::getValue).map { details ->
                // Stay with the text in the box, else devices would overwrite each other's forever.
                remote.podcasts.firstOrNull { it.feedUrl == details.feedUrl } ?: details
            },
            episodes = limit(episodes.values, upNext.toHashSet()),
            upNext = upNext,
            settings = keyed(
                baseLocal.settings.entries.map { it.toPair() }, local.settings.entries.map { it.toPair() },
                baseRemote.settings.entries.map { it.toPair() }, remote.settings.entries.map { it.toPair() }, { it.first },
            ) { _, l, _, r -> if (localWins) l else r }.values.sortedBy { it.first }.toMap(),
        )
    }

    private fun List<SyncFavorite>.ids() = map { it.station.uuid }

    /** One value of an entry both sides have. */
    private fun <T> pick(baseLocal: T?, local: T, baseRemote: T?, remote: T, localWins: Boolean): T = when {
        local == remote -> local
        localWins && local == baseLocal -> remote
        localWins && remote == baseRemote -> local
        else -> if (localWins) local else remote
    }

    private fun <T : Any, K> keyed(
        baseLocal: List<T>,
        local: List<T>,
        baseRemote: List<T>,
        remote: List<T>,
        key: (T) -> K,
        /** Both sides have changed the entry, or nobody knows who did. */
        both: (baseLocal: T?, local: T, baseRemote: T?, remote: T) -> T,
    ): Map<K, T> {
        val bl = baseLocal.associateBy(key)
        val l = local.associateBy(key)
        val br = baseRemote.associateBy(key)
        val r = remote.associateBy(key)
        val result = LinkedHashMap<K, T>()
        for (id in r.keys + l.keys) {
            val mine = l[id]
            val theirs = r[id]
            val merged = when {
                mine == theirs -> mine
                mine == bl[id] -> theirs
                theirs == br[id] -> mine
                mine == null -> theirs
                theirs == null -> mine
                else -> both(bl[id], mine, br[id], theirs)
            }
            if (merged != null) result[id] = merged
        }
        return result
    }

    /** Folders are the same when only upper and lower case differ. One that is used is never missing. */
    private fun folders(
        baseLocal: SyncDocument,
        local: SyncDocument,
        baseRemote: SyncDocument,
        remote: SyncDocument,
        favorites: List<SyncFavorite>,
        localWins: Boolean,
    ): List<String> {
        fun List<String>.keys() = map(FavoriteFolder::nameKey)
        val merged = keyed(baseLocal.folders, local.folders, baseRemote.folders, remote.folders, FavoriteFolder::nameKey) { bl, l, br, r ->
            pick(bl.orEmpty(), l, br.orEmpty(), r, localWins)
        }.toMutableMap()
        favorites.forEach { favorite -> favorite.folder?.let { merged.putIfAbsent(FavoriteFolder.nameKey(it), it) } }
        return order(
            baseLocal.folders.keys(), local.folders.keys(), baseRemote.folders.keys(), remote.folders.keys(), merged.keys, localWins,
        ).map(merged::getValue)
    }

    /** Progress is never deleted, only replaced; the box holds the latest [MAX_EPISODES]. */
    private fun episodes(
        baseLocal: SyncDocument,
        local: SyncDocument,
        baseRemote: SyncDocument,
        remote: SyncDocument,
    ): Map<BackupEpisodeRef, SyncEpisode> {
        val bl = baseLocal.episodes.associateBy { it.ref }
        val br = baseRemote.episodes.associateBy { it.ref }
        val result = remote.episodes.associateByTo(LinkedHashMap()) { it.ref }
        for (mine in local.episodes) {
            val theirs = result[mine.ref]
            result[mine.ref] = when {
                theirs == null -> mine
                mine.hasSameProgress(theirs) -> theirs
                bl[mine.ref]?.hasSameProgress(mine) == true -> theirs
                br[mine.ref]?.hasSameProgress(theirs) == true -> theirs.withProgressOf(mine)
                else -> if (PROGRESS.compare(mine, theirs) > 0) theirs.withProgressOf(mine) else theirs
            }
        }
        return result
    }

    private fun SyncEpisode.withProgressOf(other: SyncEpisode) =
        copy(positionMs = other.positionMs, played = other.played, updatedAtMs = other.updatedAtMs)

    /** Later wins; at the same moment the one that got further. */
    private val PROGRESS = compareBy<SyncEpisode>({ it.updatedAtMs }, { it.played }, { it.positionMs })

    private fun limit(episodes: Collection<SyncEpisode>, queued: Set<BackupEpisodeRef>): List<SyncEpisode> =
        episodes
            .sortedWith(
                compareByDescending<SyncEpisode> { it.ref in queued }.thenByDescending { it.updatedAtMs }
                    .thenBy { it.feedUrl }.thenBy { it.guid },
            )
            .take(MAX_EPISODES)
            .sortedWith(compareBy({ it.feedUrl }, { it.guid }))

    /**
     * Order of the entries in [kept]. The side that moved something decides; what only the other
     * side has goes next to its neighbour there, or to the end.
     */
    internal fun <K> order(baseLocal: List<K>, local: List<K>, baseRemote: List<K>, remote: List<K>, kept: Set<K>, localWins: Boolean): List<K> {
        val movedHere = localWins && isReordered(baseLocal, local)
        val (first, second) = if (movedHere) local to remote else remote to local
        val result = first.filterTo(ArrayList()) { it in kept }
        val placed = result.toHashSet()
        second.forEachIndexed { index, entry ->
            if (entry !in kept || !placed.add(entry)) return@forEachIndexed
            val before = (index - 1 downTo 0).firstOrNull { second[it] in placed }
            // Not itself: it was added to "placed" above, but is not in the list yet.
            val after = (index + 1..second.lastIndex).firstOrNull { second[it] in placed }
            when {
                before != null -> result.add(result.indexOf(second[before]) + 1, entry)
                after != null -> result.add(result.indexOf(second[after]), entry)
                else -> result.add(entry)
            }
        }
        // Folders known only through a favorite.
        kept.filterTo(result) { placed.add(it) }
        return result
    }

    private fun <K> isReordered(before: List<K>, after: List<K>): Boolean {
        val common = before.toHashSet().apply { retainAll(after.toHashSet()) }
        return before.filter { it in common } != after.filter { it in common }
    }
}
