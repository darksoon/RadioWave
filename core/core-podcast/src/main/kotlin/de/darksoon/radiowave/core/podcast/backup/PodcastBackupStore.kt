// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.backup

import android.util.Log
import de.darksoon.radiowave.core.podcast.data.EpisodeQueue
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.db.PodcastBackupDao
import de.darksoon.radiowave.core.podcast.db.SyncUpdate
import de.darksoon.radiowave.core.podcast.db.PodcastEntity
import de.darksoon.radiowave.core.podcast.db.EpisodeDownloadEntity
import de.darksoon.radiowave.core.podcast.db.PodcastDao
import de.darksoon.radiowave.core.podcast.discover.DiscoverSettings
import de.darksoon.radiowave.core.podcast.download.CleanupRules
import de.darksoon.radiowave.core.podcast.download.DownloadFiles
import de.darksoon.radiowave.core.podcast.download.DownloadSettings
import de.darksoon.radiowave.core.podcast.download.PodcastDownloadManager
import de.darksoon.radiowave.core.podcast.playback.PodcastPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** The podcast side of a full backup: subscriptions, progress, "Up next" and podcast settings. */
@Singleton
class PodcastBackupStore @Inject constructor(
    private val backupDao: PodcastBackupDao,
    private val dao: PodcastDao,
    private val repository: PodcastRepository,
    private val downloads: PodcastDownloadManager,
    private val files: DownloadFiles,
    private val downloadSettings: DownloadSettings,
    private val discoverSettings: DiscoverSettings,
    private val queue: EpisodeQueue,
    private val player: PodcastPlayer,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun read(maxEpisodes: Int): BackupPodcasts = backupDao.read(maxEpisodes)

    /** See [PodcastBackupDao.restore]. Works without network; the feeds are loaded afterwards. */
    suspend fun restore(backup: BackupPodcasts, replace: Boolean) {
        val podcastsBefore = dao.getPodcasts()
        val downloadsBefore = dao.getDownloads()
        backupDao.restore(backup, replace, EpisodeQueue.MAX_EPISODES)
        tidyUp(podcastsBefore, downloadsBefore)
    }

    suspend fun readForSync(maxEpisodes: Int): BackupPodcasts = backupDao.readForSync(maxEpisodes)

    /** See [PodcastBackupDao.update]. */
    suspend fun update(maxEpisodes: Int, transform: (BackupPodcasts) -> BackupPodcasts): SyncUpdate {
        val podcastsBefore = dao.getPodcasts()
        val downloadsBefore = dao.getDownloads()
        val update = backupDao.update(maxEpisodes, EpisodeQueue.MAX_EPISODES, transform)
        withContext(Dispatchers.Main) { update.progress.forEach { player.onProgressSynced(it.episodeId, it.positionMs) } }
        tidyUp(podcastsBefore, downloadsBefore)
        return update
    }

    private suspend fun tidyUp(podcastsBefore: List<PodcastEntity>, downloadsBefore: List<EpisodeDownloadEntity>) {
        // Committed. What follows only tidies up; it must not make the restore look failed.
        try {
            val podcastsNow = dao.getPodcasts()
            val idsNow = podcastsNow.mapTo(HashSet()) { it.id }
            withContext(Dispatchers.Main) {
                podcastsBefore.filter { it.id !in idsNow }.forEach { player.onPodcastRemoved(it.id) }
            }
            // Files of podcasts that are gone; their rows went with them.
            downloadsBefore.filter { dao.getDownload(it.episodeId) == null }.forEach { download ->
                downloads.delete(download.episodeId)
                files.delete(download.episodeId, download.fileName)
            }
            val idsBefore = podcastsBefore.mapTo(HashSet()) { it.id }
            loadFeeds(podcastsNow.map { it.id }.filter { it !in idsBefore })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Could not tidy up after the restore", e)
        }
    }

    /** Descriptions, chapters and the other episodes. Without network the next refresh brings them. */
    private fun loadFeeds(podcastIds: List<Long>) {
        scope.launch {
            for (id in podcastIds) {
                runCatching { repository.refresh(id) }.onFailure { Log.w(LOG_TAG, "Feed not loaded", it) }
            }
        }
    }

    fun readSettings(): BackupPodcastSettings {
        val rules = downloadSettings.cleanupRules.value
        return BackupPodcastSettings(
            speed = player.state.value.speed,
            autoContinue = queue.autoContinue.value,
            downloadOnMobileData = downloadSettings.allowMobileData.value,
            suggestions = discoverSettings.suggestionsEnabled.value,
            cleanupPlayed = rules.deletePlayed,
            cleanupKeepPerPodcast = rules.keepPerPodcast,
            cleanupMaxBytes = rules.maxBytes,
            cleanupIncludeManual = rules.includeManual,
        )
    }

    /**
     * Cleanup rules of a backup only apply on a device without downloads, unless [exact]: the
     * settings screen asks before a rule deletes something, a restore must not do it unasked.
     */
    suspend fun restoreSettings(settings: BackupPodcastSettings, exact: Boolean) {
        withContext(Dispatchers.Main) { player.setSpeed(settings.speed) }
        queue.setAutoContinue(settings.autoContinue)
        discoverSettings.setSuggestionsEnabled(settings.suggestions)
        downloads.setAllowMobileData(settings.downloadOnMobileData)
        if (exact || dao.getDownloads().isEmpty()) {
            downloadSettings.setCleanupRules(
                CleanupRules(
                    deletePlayed = settings.cleanupPlayed,
                    keepPerPodcast = settings.cleanupKeepPerPodcast,
                    maxBytes = settings.cleanupMaxBytes,
                    includeManual = settings.cleanupIncludeManual,
                ),
            )
        }
    }

    private companion object {
        const val LOG_TAG = "PodcastBackup"
    }
}
