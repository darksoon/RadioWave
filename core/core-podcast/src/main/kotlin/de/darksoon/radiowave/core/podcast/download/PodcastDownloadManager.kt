// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import de.darksoon.radiowave.core.podcast.data.NewEpisodesListener
import de.darksoon.radiowave.core.podcast.db.EpisodeDownloadEntity
import de.darksoon.radiowave.core.podcast.db.PodcastDao
import de.darksoon.radiowave.core.podcast.model.DownloadStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Space used by podcast downloads (finished and partial files). */
data class DownloadStorage(val usedBytes: Long, val downloadedEpisodes: Int)

sealed interface EnqueueResult {
    /** Queued; [waitingForWifi] when it will only start once an unmetered network is there. */
    data class Queued(val waitingForWifi: Boolean) : EnqueueResult
    data object AlreadyDownloaded : EnqueueResult
    data object NotDownloadable : EnqueueResult
    data object UnknownEpisode : EnqueueResult
}

/**
 * Episode downloads: queue, cancel, delete, storage and the per-podcast auto-download.
 *
 * Why WorkManager and not Media3's DownloadService: the downloads are plain files in a folder
 * of their own (exact storage figure, trivial deletion, "play the local file if it is there"
 * without routing the player through a cache), WorkManager's network constraint maps 1:1 to
 * the Wi-Fi-only setting and survives reboots, and no `dataSync` foreground service is needed
 * (no extra foreground-service type to declare, no Android 15 daily limit for it). A job
 * stopped by the system resumes with an HTTP range request.
 */
class PodcastDownloadManager(
    private val context: Context,
    private val dao: PodcastDao,
    private val files: DownloadFiles,
    private val settings: DownloadSettings,
    private val workManager: () -> WorkManager = { WorkManager.getInstance(context) },
    private val clock: () -> Long = System::currentTimeMillis,
) : NewEpisodesListener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val allowMobileData = settings.allowMobileData

    /**
     * Leftovers of a download deleted while its job was still writing. It reads the rows once
     * and then deletes every file without one, so a download queued in between would lose its
     * file: [enqueue] waits for it.
     */
    private val startupCleanup: Job = scope.launch {
        runCatching {
            val known = dao.getDownloads().mapTo(HashSet()) { it.episodeId }
            files.deleteOrphans(known)
        }.onFailure { Log.w(LOG_TAG, "Could not clean up the download folder", it) }
    }

    /** Returns once the startup cleanup of the download folder is done. */
    internal suspend fun awaitStartupCleanup() = startupCleanup.join()

    /** Recomputed whenever a download starts, finishes or is deleted. */
    fun observeStorage(): Flow<DownloadStorage> = dao.observeDownloads()
        .map { downloads ->
            DownloadStorage(
                usedBytes = files.usedBytes(),
                downloadedEpisodes = downloads.count { it.status == DownloadStatus.COMPLETED.name },
            )
        }
        .distinctUntilChanged()
        .flowOn(Dispatchers.IO)

    suspend fun enqueue(episodeId: Long, automatic: Boolean = false): EnqueueResult = withContext(Dispatchers.IO) {
        awaitStartupCleanup()
        val episode = dao.getEpisode(episodeId)?.episode ?: return@withContext EnqueueResult.UnknownEpisode
        if (!DownloadPolicy.isDownloadable(episode.audioUrl, episode.mimeType)) return@withContext EnqueueResult.NotDownloadable
        val existing = dao.getDownload(episodeId)
        if (existing?.status == DownloadStatus.COMPLETED.name && existing.fileName?.let(files::file)?.isFile == true) {
            return@withContext EnqueueResult.AlreadyDownloaded
        }
        // A partial file of the same address is continued; anything else starts from zero.
        val partial = existing?.takeIf { it.sourceUrl == episode.audioUrl && it.status != DownloadStatus.COMPLETED.name }
        // Same job generation when continuing, a new one otherwise: an older job that still
        // runs (deleted and queued again) then writes neither the row nor the new part file.
        val generation = partial?.generation ?: nextGeneration(existing?.generation ?: 0L)
        dao.upsertDownload(
            EpisodeDownloadEntity(
                episodeId = episodeId,
                status = DownloadStatus.QUEUED.name,
                downloadedBytes = partial?.downloadedBytes ?: 0L,
                totalBytes = partial?.totalBytes,
                fileName = null,
                sourceUrl = episode.audioUrl,
                validator = partial?.validator,
                error = null,
                automatic = automatic && existing == null,
                updatedAtMs = clock(),
                generation = generation,
            ),
        )
        if (partial == null) files.deleteParts(episodeId)
        schedule(episodeId, generation, if (partial == null) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP)
        val allowMobile = settings.allowMobileData.value
        EnqueueResult.Queued(waitingForWifi = !DownloadPolicy.mayDownloadOn(currentConnection(), allowMobile) && !allowMobile)
    }

    /** Cancels a running/queued download or deletes a finished one, file included. */
    suspend fun delete(episodeId: Long) = withContext(Dispatchers.IO) {
        val existing = dao.getDownload(episodeId)
        // Row first: a job finishing right now then sees "deleted" and removes its file.
        dao.deleteDownload(episodeId)
        runCatching { workManager().cancelUniqueWork(EpisodeDownloadWorker.uniqueName(episodeId)) }
        files.delete(episodeId, existing?.fileName)
    }

    /** Before unfollowing a podcast: its episode files go with it. */
    suspend fun deleteForPodcast(podcastId: Long) = withContext(Dispatchers.IO) {
        dao.getDownloadsOfPodcast(podcastId).forEach { delete(it.episodeId) }
    }

    /**
     * Deletes every download. The files go even when the database refuses (storage full):
     * that makes room, so the rows get a second try. False when they are still there.
     */
    suspend fun deleteAll(): Boolean = withContext(Dispatchers.IO) {
        runCatching { workManager().cancelAllWorkByTag(EpisodeDownloadWorker.TAG) }
        val rowsDeleted = deleteAllRows()
        files.deleteAll()
        rowsDeleted || deleteAllRows()
    }

    private suspend fun deleteAllRows(): Boolean = try {
        dao.deleteAllDownloads()
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w(LOG_TAG, "Could not delete the download list", error)
        false
    }

    /** Changes the network rule and re-plans waiting downloads with it. */
    suspend fun setAllowMobileData(allowed: Boolean) = withContext(Dispatchers.IO) {
        if (settings.allowMobileData.value == allowed) return@withContext
        settings.setAllowMobileData(allowed)
        // REPLACE stops a running job; it continues from its partial file under the new rule.
        dao.getDownloads()
            .filter { DownloadStatus.parse(it.status).isActive }
            .forEach { schedule(it.episodeId, it.generation, ExistingWorkPolicy.REPLACE) }
    }

    /** Turns auto-download on/off; turning it on also fetches the newest episode right away. */
    suspend fun setAutoDownload(podcastId: Long, enabled: Boolean) {
        dao.setAutoDownload(podcastId, enabled)
        if (enabled) {
            dao.getLatestEpisodes(podcastId, limit = 1).firstOrNull()
                ?.takeIf { !it.played && it.downloadStatus == null }
                ?.let { enqueue(it.episode.id, automatic = true) }
        }
    }

    /**
     * After a refresh: the newest of the new episodes is downloaded when the podcast has
     * auto-download on. Only new episodes — one the listener deleted is never fetched again.
     */
    override suspend fun onNewEpisodes(podcastId: Long, episodeIds: List<Long>) {
        if (episodeIds.isEmpty()) return
        val podcast = dao.getPodcast(podcastId) ?: return
        if (!podcast.autoDownload) return
        val newest = dao.getLatestEpisodes(podcastId, limit = 1).firstOrNull() ?: return
        if (newest.episode.id !in episodeIds || newest.played) return
        enqueue(newest.episode.id, automatic = true)
    }

    private fun schedule(episodeId: Long, generation: Long, policy: ExistingWorkPolicy) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(DownloadPolicy.requiredNetworkType(settings.allowMobileData.value))
            .setRequiresStorageNotLow(true)
            .build()
        val request = OneTimeWorkRequestBuilder<EpisodeDownloadWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .setInputData(
                workDataOf(
                    EpisodeDownloadWorker.KEY_EPISODE_ID to episodeId,
                    EpisodeDownloadWorker.KEY_GENERATION to generation,
                ),
            )
            .addTag(EpisodeDownloadWorker.TAG)
            .build()
        runCatching { workManager().enqueueUniqueWork(EpisodeDownloadWorker.uniqueName(episodeId), policy, request) }
            .onFailure { Log.w(LOG_TAG, "Could not schedule download of episode $episodeId", it) }
    }

    private val lastGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    /** Time-based (unique across restarts) and strictly increasing within the process. */
    private fun nextGeneration(previous: Long): Long =
        lastGeneration.updateAndGet { last -> maxOf(clock(), last + 1L, previous + 1L) }

    private fun currentConnection(): DownloadPolicy.Connection {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return DownloadPolicy.Connection.NONE
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork ?: return DownloadPolicy.Connection.NONE)
            ?: return DownloadPolicy.Connection.NONE
        return if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) {
            DownloadPolicy.Connection.UNMETERED
        } else {
            DownloadPolicy.Connection.METERED
        }
    }

    private companion object {
        const val LOG_TAG = "PodcastDownloads"
        const val BACKOFF_SECONDS = 30L
    }
}
