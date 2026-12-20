// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import android.util.Log
import de.darksoon.radiowave.core.podcast.db.PodcastDao
import de.darksoon.radiowave.core.podcast.model.DownloadStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File

/**
 * One run of a download job (what [EpisodeDownloadWorker] executes): loads the file, keeps the
 * `episode_downloads` row current and decides whether the job should be retried.
 *
 * Every write is tied to the job's generation (see EpisodeDownloadEntity.generation): a job
 * whose download was deleted — or deleted and queued again — changes nothing, and its own
 * `.part` file is the only file it ever writes.
 */
class DownloadRunner(
    private val dao: PodcastDao,
    private val files: DownloadFiles,
    private val downloader: EpisodeDownloader,
    private val usableSpace: () -> Long = { files.directory.usableSpace },
    private val clock: () -> Long = System::currentTimeMillis,
) {

    enum class Outcome { DONE, RETRY, FAILED }

    /**
     * @param generation generation the job was queued for; negative (no value) means "the
     *   current one".
     * @param attempt WorkManager's run counter: network retries and runs stopped by the system.
     */
    suspend fun run(episodeId: Long, generation: Long, attempt: Int): Outcome {
        val download = dao.getDownload(episodeId) ?: return Outcome.DONE
        val gen = if (generation < 0L) download.generation else generation
        // Queued again meanwhile: the newer job does the work.
        if (download.generation != gen) return Outcome.DONE
        if (download.status == DownloadStatus.COMPLETED.name) return Outcome.DONE
        val episode = dao.getEpisode(episodeId)?.episode ?: return Outcome.DONE
        if (!DownloadPolicy.isDownloadable(episode.audioUrl, episode.mimeType)) {
            dao.markDownloadStatus(episodeId, gen, DownloadStatus.FAILED.name, DownloadError.NOT_DOWNLOADABLE.name, clock())
            return Outcome.FAILED
        }
        // A job stopped by the system's time limit over and over (very slow network): give up
        // at some point instead of running forever. Each run continues from its partial file.
        if (attempt >= DownloadPolicy.MAX_RUNS) {
            dao.markDownloadStatus(episodeId, gen, DownloadStatus.FAILED.name, DownloadError.NETWORK.name, clock())
            return Outcome.FAILED
        }
        if (!files.ensureDirectory()) {
            dao.markDownloadStatus(episodeId, gen, DownloadStatus.FAILED.name, DownloadError.NO_SPACE.name, clock())
            return Outcome.FAILED
        }
        // Leftovers of older jobs of this episode.
        files.deleteParts(episodeId, keepGeneration = gen)
        val part = files.partFile(episodeId, gen)
        var validator = download.validator
        var expectedTotal = download.totalBytes
        // The feed changed the enclosure: the partial file belongs to another address.
        if (download.sourceUrl != episode.audioUrl) {
            part.delete()
            validator = null
            expectedTotal = null
            dao.upsertDownload(
                download.copy(sourceUrl = episode.audioUrl, downloadedBytes = 0L, totalBytes = null, validator = null, updatedAtMs = clock()),
            )
        }
        val canResume = validator != null || expectedTotal != null
        val resumeFrom = if (canResume && part.isFile) part.length() else 0L
        if (dao.updateDownloadProgress(episodeId, gen, DownloadStatus.DOWNLOADING.name, resumeFrom, expectedTotal, validator, clock()) == 0) {
            return Outcome.DONE // deleted meanwhile
        }

        val result = try {
            downloader.download(episode.audioUrl, part, validator, expectedTotal, usableSpace) { done, total, newValidator ->
                dao.updateDownloadProgress(episodeId, gen, DownloadStatus.DOWNLOADING.name, done, total, newValidator, clock())
            }
        } catch (e: CancellationException) {
            // Stopped by the system (Wi-Fi gone, job time limit) or by the user: waiting again.
            withContext(NonCancellable) {
                dao.markDownloadStatus(episodeId, gen, DownloadStatus.QUEUED.name, null, clock())
            }
            throw e
        }

        return when (result) {
            is EpisodeDownloader.Result.Success -> complete(episodeId, gen, episode.audioUrl, episode.mimeType, part, result.size)
            is EpisodeDownloader.Result.Failed -> {
                Log.w(LOG_TAG, "Download of episode $episodeId failed: ${result.error} (HTTP ${result.httpCode})")
                if (DownloadPolicy.shouldRetry(result.error, attempt)) {
                    dao.markDownloadStatus(episodeId, gen, DownloadStatus.QUEUED.name, result.error.name, clock())
                    Outcome.RETRY
                } else {
                    if (result.error != DownloadError.NETWORK) part.delete()
                    dao.markDownloadStatus(episodeId, gen, DownloadStatus.FAILED.name, result.error.name, clock())
                    Outcome.FAILED
                }
            }
        }
    }

    private suspend fun complete(
        episodeId: Long,
        generation: Long,
        audioUrl: String,
        mimeType: String?,
        part: File,
        size: Long,
    ): Outcome {
        val name = files.finalFileName(episodeId, audioUrl, mimeType)
        // Claim the row first: a job of an older generation must never touch the final file.
        if (dao.markDownloadCompleted(episodeId, generation, name, size, clock()) == 0) {
            part.delete() // deleted (or queued again) while this job ran
            return Outcome.DONE
        }
        val target = File(files.directory, name)
        target.delete()
        val moved = part.renameTo(target) || runCatching {
            part.copyTo(target, overwrite = true)
            part.delete()
        }.isSuccess
        if (!moved) {
            target.delete()
            part.delete()
            // The row says COMPLETED already; reset it so the episode can be downloaded again.
            dao.getDownload(episodeId)?.takeIf { it.generation == generation }?.let {
                dao.upsertDownload(
                    it.copy(status = DownloadStatus.FAILED.name, fileName = null, downloadedBytes = 0L, error = DownloadError.NO_SPACE.name, updatedAtMs = clock()),
                )
            }
            return Outcome.FAILED
        }
        return Outcome.DONE
    }

    private companion object {
        const val LOG_TAG = "PodcastDownload"
    }
}
