// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.darksoon.radiowave.core.podcast.download.CleanedDownload
import de.darksoon.radiowave.core.podcast.download.CleanupRules

/** Podcast download rows for Settings → Storage & Data (rendered by feature-settings). */
class PodcastDownloadSettingsUi(
    val allowMobileData: Boolean,
    /** Bytes of finished and partial downloads; null while still counting. */
    val usedBytes: Long?,
    val downloadedEpisodes: Int,
    val setAllowMobileData: (Boolean) -> Unit,
    val deleteAll: (onDone: (Boolean) -> Unit) -> Unit,
    /** "Podcast suggestions" (Settings → Privacy & data). */
    val suggestionsEnabled: Boolean,
    val setSuggestionsEnabled: (Boolean) -> Unit,
    val cleanupRules: CleanupRules,
    /** Asks first when the new rules would delete downloads right away. */
    val setCleanupRules: (CleanupRules) -> Unit,
    /** Downloads the cleanup removed, newest first. */
    val cleanedDownloads: List<CleanedDownload>,
)

@Composable
fun rememberPodcastDownloadSettings(
    viewModel: PodcastDownloadSettingsViewModel = hiltViewModel(),
): PodcastDownloadSettingsUi {
    val allowMobileData by viewModel.allowMobileData.collectAsStateWithLifecycle()
    val storage by viewModel.storage.collectAsStateWithLifecycle()
    val suggestions by viewModel.suggestionsEnabled.collectAsStateWithLifecycle()
    val cleanupRules by viewModel.cleanupRules.collectAsStateWithLifecycle()
    val cleanupHistory by viewModel.cleanupHistory.collectAsStateWithLifecycle()
    val pendingCleanup by viewModel.pendingCleanup.collectAsStateWithLifecycle()
    pendingCleanup?.let { pending ->
        ConfirmCleanupDialog(
            preview = pending.preview,
            onConfirm = viewModel::confirmCleanupRules,
            onDismiss = viewModel::dismissCleanupRules,
        )
    }
    return PodcastDownloadSettingsUi(
        allowMobileData = allowMobileData,
        usedBytes = storage?.usedBytes,
        downloadedEpisodes = storage?.downloadedEpisodes ?: 0,
        setAllowMobileData = viewModel::setAllowMobileData,
        deleteAll = viewModel::deleteAll,
        suggestionsEnabled = suggestions,
        setSuggestionsEnabled = viewModel::setSuggestionsEnabled,
        cleanupRules = cleanupRules,
        setCleanupRules = viewModel::requestCleanupRules,
        cleanedDownloads = cleanupHistory.entries,
    )
}
