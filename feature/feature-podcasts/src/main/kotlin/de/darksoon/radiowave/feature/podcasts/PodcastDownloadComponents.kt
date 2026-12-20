// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import android.text.format.Formatter
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import de.darksoon.radiowave.core.podcast.download.DownloadError
import de.darksoon.radiowave.core.podcast.model.DownloadStatus
import de.darksoon.radiowave.core.podcast.model.EpisodeDownload

/**
 * Download button of an episode: download → progress ring (tap cancels) → done (tap asks to
 * delete). A failed download shows an error mark; tapping it retries.
 */
@Composable
internal fun DownloadIconButton(
    download: EpisodeDownload,
    episodeTitle: String,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onRequestDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (download.status) {
        DownloadStatus.NONE -> IconButton(onClick = onDownload, modifier = modifier.size(48.dp)) {
            Icon(
                Icons.Outlined.Download,
                contentDescription = stringResource(R.string.podcasts_download_episode, episodeTitle),
            )
        }
        DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING -> IconButton(onClick = onCancel, modifier = modifier.size(48.dp)) {
            Box(contentAlignment = Alignment.Center) {
                val progress = download.progress
                if (download.status == DownloadStatus.DOWNLOADING && progress != null) {
                    CircularProgressIndicator(progress = { progress }, modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                } else {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                }
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(R.string.podcasts_download_cancel),
                    modifier = Modifier.size(14.dp),
                )
            }
        }
        DownloadStatus.COMPLETED -> IconButton(onClick = onRequestDelete, modifier = modifier.size(48.dp)) {
            Icon(
                Icons.Filled.DownloadDone,
                contentDescription = stringResource(R.string.podcasts_download_delete),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        DownloadStatus.FAILED -> IconButton(onClick = onDownload, modifier = modifier.size(48.dp)) {
            Icon(
                Icons.Filled.ErrorOutline,
                contentDescription = stringResource(R.string.podcasts_download_retry),
                tint = MaterialTheme.colorScheme.error,
            )
        }
    }
}

/** Short status line ("Downloaded · 54 MB", "Downloading · 40 %"), or null without a download. */
@Composable
internal fun downloadStatusText(download: EpisodeDownload): String? {
    val context = LocalContext.current
    val error = DownloadError.parse(download.error)
    return when (download.status) {
        DownloadStatus.NONE -> null
        DownloadStatus.QUEUED -> stringResource(R.string.podcasts_download_queued)
        DownloadStatus.DOWNLOADING -> download.progress?.let {
            stringResource(R.string.podcasts_download_progress, (it * 100).toInt())
        } ?: stringResource(R.string.podcasts_download_running)
        DownloadStatus.COMPLETED -> download.totalBytes?.takeIf { it > 0 }?.let {
            stringResource(R.string.podcasts_downloaded_size, Formatter.formatShortFileSize(context, it))
        } ?: stringResource(R.string.podcasts_downloaded)
        DownloadStatus.FAILED -> when (error) {
            DownloadError.NO_SPACE -> stringResource(R.string.podcasts_download_failed_space)
            DownloadError.TOO_LARGE -> stringResource(R.string.podcasts_download_failed_too_large)
            else -> stringResource(R.string.podcasts_download_failed)
        }
    }
}

@Composable
internal fun DeleteDownloadDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.podcasts_download_delete_title)) },
        text = { Text(stringResource(R.string.podcasts_download_delete_body)) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.podcasts_download_delete)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.podcasts_cancel)) }
        },
    )
}
