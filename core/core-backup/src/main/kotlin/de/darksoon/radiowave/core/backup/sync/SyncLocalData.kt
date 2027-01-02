// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import de.darksoon.radiowave.core.backup.BackupFavorites
import de.darksoon.radiowave.core.backup.BackupFile
import de.darksoon.radiowave.core.backup.BackupReader
import de.darksoon.radiowave.core.backup.toBackup
import de.darksoon.radiowave.core.backup.toRows
import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.database.dao.RadioBackupDao
import de.darksoon.radiowave.core.model.AppSettings
import de.darksoon.radiowave.core.model.FavoriteFolder
import de.darksoon.radiowave.core.model.SettingsBackupSchema
import de.darksoon.radiowave.core.podcast.backup.BackupEpisode
import de.darksoon.radiowave.core.podcast.backup.BackupEpisodeRef
import de.darksoon.radiowave.core.podcast.backup.BackupPodcast
import de.darksoon.radiowave.core.podcast.backup.BackupPodcasts
import de.darksoon.radiowave.core.podcast.backup.PodcastBackupStore
import de.darksoon.radiowave.core.podcast.data.FeedUrls
import kotlinx.serialization.json.JsonObject

/**
 * Settings that follow the user to every device. Left out on purpose: what depends on the device
 * (quality, buffer, sound, playback starting by itself, language) and everything about privacy.
 * Nobody should find something switched on that was switched off on this very device.
 */
internal object SyncSettings {
    val rules: Map<String, SettingsBackupSchema.Rule> = SettingsBackupSchema.settings.filterKeys {
        it in setOf(
            AppSettings.KEY_HOME_GENRES,
            AppSettings.KEY_HOME_START_GENRE,
            AppSettings.KEY_HOME_SHOW_RECENT,
            AppSettings.KEY_HOME_SHOW_DISCOVER,
            "home_show_frequent",
            "home_show_podcasts",
            AppSettings.KEY_THEME_MODE,
            AppSettings.KEY_DYNAMIC_COLORS,
            AppSettings.KEY_SHOW_MINIPLAYER_METADATA,
            AppSettings.KEY_SHOW_QUICK_TOASTS,
            AppSettings.KEY_NOTIFICATION_SHOW_PLAY_PAUSE,
            AppSettings.KEY_NOTIFICATION_SHOW_STOP,
            AppSettings.KEY_NOTIFICATION_SHOW_PREVIOUS,
            AppSettings.KEY_NOTIFICATION_SHOW_NEXT,
            AppSettings.KEY_NOTIFICATION_SHOW_SAVE_SONG,
            AppSettings.KEY_CONFIRM_REMOVE_FAVORITE,
        )
    }
}

/** The data of this device, as the sync sees it. */
internal class SyncLocalData(
    private val radio: RadioBackupDao,
    private val songs: SavedTracksRepository,
    private val settings: SettingsRepository,
    private val podcasts: PodcastBackupStore,
    /** Of the two databases. */
    private val databaseMarks: () -> List<Int>,
    private val reader: () -> BackupReader = { BackupReader() },
) {
    /** Changes when one of the stores was damaged and had to start anew. */
    suspend fun marks(): List<Int> = databaseMarks() + songs.syncMark() + settings.syncMark()

    suspend fun read(): SyncDocument = merge(
        favorites = favoritesPart(radio.readFavorites().toBackup()),
        songs = SyncDocument(songs = songs.allTracks()),
        settings = settingsPart(settings.storedValues(SyncSettings.rules.keys)),
        podcasts = podcastsPart(podcasts.readForSync(SyncMerge.MAX_EPISODES)),
    )

    /**
     * Brings this device from [snapshot] (what [read] returned) to [merged]. What the user changed
     * in the meantime stays and is left for the next sync. Each store changes in one step; should
     * the process die in between, the next sync arrives at the same result.
     *
     * [merged] comes from outside and is checked like a backup file. Returns what this device
     * holds of it: the base for noticing the next changes.
     */
    suspend fun apply(snapshot: SyncDocument, merged: SyncDocument): SyncDocument {
        val allowed = allowed(snapshot, merged)

        fun rebased(current: SyncDocument, part: (SyncDocument) -> SyncDocument): SyncDocument =
            SyncMerge.merge(part(snapshot).let { SyncBase(it, it) }, current, part(allowed))

        /** Read back what was stored, unless it contains changes the others don't know yet. */
        fun base(before: SyncDocument, after: SyncDocument, part: (SyncDocument) -> SyncDocument): SyncDocument =
            if (before == part(snapshot)) after else part(allowed)

        val favorites = radio.updateFavorites { rebased(favoritesPart(it.toBackup()), ::favoritesOf).toFavorites().toRows() }
            .let { (before, after) -> base(favoritesPart(before.toBackup()), favoritesPart(after.toBackup()), ::favoritesOf) }

        val tracks = songs.update { rebased(SyncDocument(songs = it), ::songsOf).songs }
            .let { (before, after) -> base(SyncDocument(songs = before), SyncDocument(songs = after), ::songsOf) }

        var values = SyncDocument()
        settings.updateValues(SyncSettings.rules.keys) { stored ->
            val before = settingsPart(stored)
            val after = rebased(before, ::settingsOf)
            values = base(before, after, ::settingsOf)
            SettingsBackupSchema.read(JsonObject(after.settings), SyncSettings.rules)
        }

        val followed = podcasts.update(SyncMerge.MAX_EPISODES) { rebased(podcastsPart(it), ::podcastsOf).toPodcasts() }
            .let { base(podcastsPart(it.before), podcastsPart(it.after), ::podcastsOf) }

        return merge(favorites, tracks, values, followed)
    }

    /**
     * [merged] without what the check refuses. What this device holds itself needs no check: it
     * would be deleted here, and then everywhere, just for being older than some rule. If others
     * changed such an entry, this device keeps its own version.
     */
    private fun allowed(snapshot: SyncDocument, merged: SyncDocument): SyncDocument {
        val checked = checked(merged)
        fun <T : Any, K> List<T>.allowed(own: List<T>, checked: List<T>, key: (T) -> K): List<T> {
            val mine = own.associateBy(key)
            val fine = checked.associateBy(key)
            return mapNotNull { entry -> entry.takeIf { mine[key(it)] == it } ?: fine[key(entry)] ?: mine[key(entry)] }
        }
        // The check also cleans addresses, which are the identity of a podcast here.
        val addresses = (merged.podcasts.map { it.feedUrl } + merged.episodes.map { it.feedUrl }).distinct()
            .associateWith { FeedUrls.normalize(it) }
        val podcastsByAddress = checked.podcasts.associateBy { it.feedUrl }
        val episodesByAddress = checked.episodes.associateBy { it.ref }
        val podcasts = merged.podcasts.allowed(
            snapshot.podcasts,
            merged.podcasts.mapNotNull { raw -> podcastsByAddress[addresses[raw.feedUrl]]?.copy(feedUrl = raw.feedUrl) },
        ) { it.feedUrl }
        val episodes = merged.episodes.allowed(
            snapshot.episodes,
            merged.episodes.mapNotNull { raw ->
                addresses[raw.feedUrl]?.let { episodesByAddress[BackupEpisodeRef(it, raw.guid)] }?.copy(feedUrl = raw.feedUrl)
            },
        ) { it.ref }
        val known = episodes.mapTo(HashSet()) { it.ref }
        val folders = merged.folders.allowed(snapshot.folders, checked.folders) { FavoriteFolder.nameKey(it) }
        val folderKeys = folders.mapTo(HashSet()) { FavoriteFolder.nameKey(it) }
        return SyncDocument(
            folders = folders,
            favorites = merged.favorites.allowed(snapshot.favorites, checked.favorites) { it.station.uuid }
                .map { if (it.folder == null || FavoriteFolder.nameKey(it.folder) in folderKeys) it else it.copy(folder = null) },
            customStations = merged.customStations.allowed(snapshot.customStations, checked.customStations) { it.uuid },
            songs = merged.songs.allowed(snapshot.songs, checked.songs) { it.id },
            podcasts = podcasts,
            episodes = episodes,
            upNext = merged.upNext.filter { it in known },
            settings = buildMap {
                for ((key, value) in merged.settings) {
                    val own = snapshot.settings[key]
                    if (own == value || checked.settings[key] == value) put(key, value) else if (own != null) put(key, own)
                }
            },
        )
    }

    private fun checked(document: SyncDocument): SyncDocument {
        val file = reader().checked(
            BackupFile(
                favorites = document.toFavorites(),
                savedTracks = document.songs,
                settings = JsonObject(document.settings),
                podcasts = document.toPodcasts(),
            ),
        )
        return merge(
            favorites = favoritesPart(file.favorites ?: BackupFavorites()),
            songs = SyncDocument(songs = file.savedTracks.orEmpty()),
            settings = SyncDocument(settings = SettingsBackupSchema.keepAllowed(file.settings ?: JsonObject(emptyMap()), SyncSettings.rules)),
            podcasts = podcastsPart(file.podcasts ?: BackupPodcasts()),
        )
    }

    private fun merge(favorites: SyncDocument, songs: SyncDocument, settings: SyncDocument, podcasts: SyncDocument) =
        favorites.copy(
            songs = songs.songs,
            settings = settings.settings,
            podcasts = podcasts.podcasts,
            episodes = podcasts.episodes,
            upNext = podcasts.upNext,
        )

    private fun favoritesOf(it: SyncDocument) =
        SyncDocument(folders = it.folders, favorites = it.favorites, customStations = it.customStations)
    private fun songsOf(it: SyncDocument) = SyncDocument(songs = it.songs)
    private fun settingsOf(it: SyncDocument) = SyncDocument(settings = it.settings)
    private fun podcastsOf(it: SyncDocument) = SyncDocument(podcasts = it.podcasts, episodes = it.episodes, upNext = it.upNext)

    private fun settingsPart(values: Map<String, Any>) = SyncDocument(settings = SettingsBackupSchema.write(values, SyncSettings.rules))

    private fun favoritesPart(favorites: BackupFavorites) = SyncDocument(
        folders = favorites.folders,
        favorites = favorites.stations.map { SyncFavorite(it, favorites.stationFolders[it.uuid]) },
        customStations = favorites.customStations,
    )

    private fun SyncDocument.toFavorites() = BackupFavorites(
        folders = folders,
        stations = favorites.map { it.station },
        stationFolders = favorites.mapNotNull { favorite -> favorite.folder?.let { favorite.station.uuid to it } }.toMap(),
        customStations = customStations,
    )

    private fun podcastsPart(backup: BackupPodcasts) = SyncDocument(
        podcasts = backup.podcasts.map { SyncPodcast(it.feedUrl, it.title, it.author, it.artworkUrl, it.websiteUrl) }.sortedBy { it.feedUrl },
        episodes = backup.podcasts.flatMap { podcast ->
            podcast.episodes.map {
                SyncEpisode(
                    podcast.feedUrl, it.guid, it.title, it.audioUrl, it.mimeType, it.publishedAtMs, it.durationMs,
                    it.positionMs, it.played, it.updatedAtMs,
                )
            }
        }.sortedWith(compareBy({ it.feedUrl }, { it.guid })),
        upNext = backup.upNext,
    )

    private fun SyncDocument.toPodcasts(): BackupPodcasts {
        val byFeed = episodes.groupBy { it.feedUrl }
        val now = System.currentTimeMillis()
        return BackupPodcasts(
            podcasts = podcasts.map { podcast ->
                BackupPodcast(
                    feedUrl = podcast.feedUrl, title = podcast.title, author = podcast.author,
                    artworkUrl = podcast.artworkUrl, websiteUrl = podcast.websiteUrl, subscribedAtMs = now,
                    episodes = byFeed[podcast.feedUrl].orEmpty().map {
                        BackupEpisode(
                            it.guid, it.title, it.audioUrl, it.mimeType, it.publishedAtMs, it.durationMs,
                            it.positionMs, it.played, it.updatedAtMs,
                        )
                    },
                )
            },
            upNext = upNext,
        )
    }
}
