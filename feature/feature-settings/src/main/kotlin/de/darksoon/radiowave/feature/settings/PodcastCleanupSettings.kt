// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.darksoon.radiowave.core.podcast.download.CleanupRules
import de.darksoon.radiowave.feature.podcasts.CleanupHistoryDialog
import de.darksoon.radiowave.feature.podcasts.PodcastDownloadSettingsUi

/** Settings → Privacy & data: what tidies up podcast downloads; everything off by default. */
@Composable
internal fun PodcastCleanupSettings(downloads: PodcastDownloadSettingsUi) {
    val rules = downloads.cleanupRules
    val context = LocalContext.current
    var showHistory by rememberSaveable { mutableStateOf(false) }
    Column {
        Text(
            text = stringResource(R.string.settings_podcast_cleanup_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp),
        )
        Text(
            text = stringResource(R.string.settings_podcast_cleanup_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp),
        )
        SettingToggleRow(
            title = stringResource(R.string.settings_podcast_cleanup_played_title),
            subtitle = stringResource(R.string.settings_podcast_cleanup_played_subtitle),
            checked = rules.deletePlayed,
            onCheckedChange = { downloads.setCleanupRules(rules.copy(deletePlayed = it)) },
        )
        SettingChoiceRow(
            title = stringResource(R.string.settings_podcast_cleanup_keep_title),
            options = CleanupRules.KEEP_CHOICES.map { count ->
                ChoiceOption(
                    count.toString(),
                    when (count) {
                        0 -> stringResource(R.string.settings_podcast_cleanup_keep_all)
                        1 -> stringResource(R.string.settings_podcast_cleanup_keep_one)
                        else -> stringResource(R.string.settings_podcast_cleanup_keep_count, count)
                    },
                )
            },
            selectedValue = rules.keepPerPodcast.toString(),
            onSelected = { downloads.setCleanupRules(rules.copy(keepPerPodcast = it.toInt())) },
            hint = stringResource(R.string.settings_podcast_cleanup_keep_hint),
        )
        SettingChoiceRow(
            title = stringResource(R.string.settings_podcast_cleanup_size_title),
            options = CleanupRules.SIZE_CHOICES.map { bytes ->
                ChoiceOption(
                    bytes.toString(),
                    if (bytes == 0L) {
                        stringResource(R.string.settings_podcast_cleanup_size_unlimited)
                    } else {
                        Formatter.formatShortFileSize(context, bytes)
                    },
                )
            },
            selectedValue = rules.maxBytes.toString(),
            onSelected = { downloads.setCleanupRules(rules.copy(maxBytes = it.toLong())) },
            hint = stringResource(R.string.settings_podcast_cleanup_size_hint),
        )
        SettingToggleRow(
            title = stringResource(R.string.settings_podcast_cleanup_manual_title),
            subtitle = stringResource(R.string.settings_podcast_cleanup_manual_subtitle),
            checked = rules.includeManual,
            onCheckedChange = { downloads.setCleanupRules(rules.copy(includeManual = it)) },
        )
        if (downloads.cleanedDownloads.isNotEmpty()) {
            TextButton(onClick = { showHistory = true }, modifier = Modifier.padding(horizontal = 4.dp)) {
                Text(stringResource(R.string.settings_podcast_cleanup_history))
            }
        }
    }
    if (showHistory) {
        CleanupHistoryDialog(removed = downloads.cleanedDownloads, onDismiss = { showHistory = false })
    }
}
