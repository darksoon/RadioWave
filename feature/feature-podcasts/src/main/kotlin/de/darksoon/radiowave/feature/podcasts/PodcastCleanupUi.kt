// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.darksoon.radiowave.core.podcast.download.CleanedDownload
import de.darksoon.radiowave.core.podcast.download.CleanupPreview
import de.darksoon.radiowave.core.podcast.download.CleanupReason

/** Tells in the library that downloads were deleted automatically, until dismissed. */
@Composable
internal fun CleanupNotice(
    removed: List<CleanedDownload>,
    onShow: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (removed.isEmpty()) return
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = pluralStringResource(
                    R.plurals.podcasts_cleanup_notice,
                    removed.size,
                    removed.size,
                    Formatter.formatShortFileSize(LocalContext.current, removed.sumOf { it.bytes }),
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onShow) { Text(stringResource(R.string.podcasts_cleanup_show)) }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.podcasts_cleanup_dismiss))
            }
        }
    }
}

/** The removed downloads with the reason; from the library notice and from the settings. */
@Composable
fun CleanupHistoryDialog(removed: List<CleanedDownload>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.podcasts_cleanup_history_title)) },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(removed) { download ->
                    Column {
                        Text(
                            text = download.title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = listOf(
                                download.podcastTitle,
                                Formatter.formatShortFileSize(context, download.bytes),
                                formatDate(download.atMs),
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(
                                when (download.reason) {
                                    CleanupReason.PLAYED -> R.string.podcasts_cleanup_reason_played
                                    CleanupReason.OLDER_EPISODE -> R.string.podcasts_cleanup_reason_older
                                    CleanupReason.STORAGE_LIMIT -> R.string.podcasts_cleanup_reason_storage
                                },
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.podcasts_close)) }
        },
    )
}

/** A new rule would delete downloads right away: say how many before it is turned on. */
@Composable
internal fun ConfirmCleanupDialog(preview: CleanupPreview, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.podcasts_cleanup_confirm_title)) },
        text = {
            Text(
                pluralStringResource(
                    R.plurals.podcasts_cleanup_confirm_body,
                    preview.downloads,
                    preview.downloads,
                    Formatter.formatShortFileSize(LocalContext.current, preview.bytes),
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.podcasts_cleanup_confirm_action)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.podcasts_cancel)) }
        },
    )
}
