// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import android.util.Log
import de.darksoon.radiowave.core.podcast.db.PodcastDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What turning on [CleanupRules] would delete right away. */
data class CleanupPreview(val downloads: Int, val bytes: Long)

/**
 * Removes finished downloads by the user's [CleanupRules] (see [CleanupPlanner]) and writes down
 * what went. Follows downloads, progress, rules and player by itself; with all rules off it does
 * not even open the podcast database.
 */
class DownloadCleaner(
    private val dao: () -> PodcastDao,
    private val files: DownloadFiles,
    private val settings: DownloadSettings,
    private val inUse: EpisodeInUse,
    private val log: CleanupLog,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    fun start(scope: CoroutineScope): Job = scope.launch {
        settings.cleanupRules
            .flatMapLatest { rules ->
                if (!rules.isActive) {
                    flowOf(emptyList<Long>())
                } else {
                    combine(dao().observeCleanupCandidates(), inUse.id) { downloads, loaded ->
                        CleanupPlanner.plan(downloads, rules, loaded).map { it.download.episodeId }
                    }
                }
            }
            .distinctUntilChanged()
            // Time to take back a "played" that was tapped by mistake.
            .debounce(SETTLE_MS)
            .catch { error -> Log.w(LOG_TAG, "Automatic cleanup stopped", error) }
            .collect { planned -> if (planned.isNotEmpty()) cleanSafely() }
    }

    /** What [rules] would delete right now. */
    suspend fun preview(rules: CleanupRules): CleanupPreview = withContext(Dispatchers.IO) {
        if (!rules.isActive) return@withContext CleanupPreview(0, 0L)
        val removals = CleanupPlanner.plan(dao().getCleanupCandidates(), rules, inUse.id.value)
        CleanupPreview(removals.size, removals.sumOf { it.download.bytes })
    }

    /** Applies the current rules once and returns what was deleted. */
    suspend fun clean(): List<CleanedDownload> = withContext(Dispatchers.IO) {
        inUse.whileNobodyClaims { loaded ->
            // Planned again from the current state: things may have changed since the trigger.
            val cleaned = CleanupPlanner.plan(dao().getCleanupCandidates(), settings.cleanupRules.value, loaded)
                .filter { (download, _) -> delete(download) }
                .map { (download, reason) ->
                    CleanedDownload(download.title, download.podcastTitle, download.bytes, reason, clock())
                }
            log.add(cleaned)
            cleaned
        }
    }

    private suspend fun delete(download: CleanupCandidate): Boolean {
        // Row first, and only this very download: one queued again meanwhile keeps its row and file.
        if (dao().deleteCompletedDownload(download.episodeId, download.generation) == 0) return false
        download.fileName?.let(files::file)?.delete()
        return true
    }

    private suspend fun cleanSafely() {
        try {
            clean()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Could not clean up downloads", e)
        }
    }

    companion object {
        private const val LOG_TAG = "PodcastCleanup"
        const val SETTLE_MS = 5_000L
    }
}
