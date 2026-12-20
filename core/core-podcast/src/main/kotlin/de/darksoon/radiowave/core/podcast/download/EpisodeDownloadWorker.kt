// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/**
 * WorkManager job for one episode download (see [PodcastDownloadManager] for why WorkManager).
 * Runs without a foreground service: a job that hits the system's time limit is stopped and
 * continues later from where it stopped (HTTP range), up to DownloadPolicy.MAX_RUNS runs.
 */
class EpisodeDownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface WorkerEntryPoint {
        fun downloadRunner(): DownloadRunner
    }

    override suspend fun doWork(): Result {
        val episodeId = inputData.getLong(KEY_EPISODE_ID, -1L)
        if (episodeId <= 0L) return Result.failure()
        val runner = EntryPointAccessors.fromApplication(applicationContext, WorkerEntryPoint::class.java).downloadRunner()
        val generation = inputData.getLong(KEY_GENERATION, -1L)
        return when (runner.run(episodeId, generation, runAttemptCount)) {
            DownloadRunner.Outcome.DONE -> Result.success()
            DownloadRunner.Outcome.RETRY -> Result.retry()
            DownloadRunner.Outcome.FAILED -> Result.failure()
        }
    }

    companion object {
        const val KEY_EPISODE_ID = "episode_id"
        const val KEY_GENERATION = "generation"
        const val TAG = "podcast_download"

        fun uniqueName(episodeId: Long) = "podcast_download_$episodeId"
    }
}
