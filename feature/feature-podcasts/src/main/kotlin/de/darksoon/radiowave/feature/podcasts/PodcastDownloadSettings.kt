// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle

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
)

@Composable
fun rememberPodcastDownloadSettings(
    viewModel: PodcastDownloadSettingsViewModel = hiltViewModel(),
): PodcastDownloadSettingsUi {
    val allowMobileData by viewModel.allowMobileData.collectAsStateWithLifecycle()
    val storage by viewModel.storage.collectAsStateWithLifecycle()
    val suggestions by viewModel.suggestionsEnabled.collectAsStateWithLifecycle()
    return PodcastDownloadSettingsUi(
        allowMobileData = allowMobileData,
        usedBytes = storage?.usedBytes,
        downloadedEpisodes = storage?.downloadedEpisodes ?: 0,
        setAllowMobileData = viewModel::setAllowMobileData,
        deleteAll = viewModel::deleteAll,
        suggestionsEnabled = suggestions,
        setSuggestionsEnabled = viewModel::setSuggestionsEnabled,
    )
}
