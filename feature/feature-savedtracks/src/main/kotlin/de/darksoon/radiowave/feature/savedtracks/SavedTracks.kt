// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.savedtracks

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.model.SavedTrack
import de.darksoon.radiowave.core.model.SavedTracksExport
import de.darksoon.radiowave.core.model.TrackInfo
import java.time.LocalDate

/*
 * SavedTracksButton (list dialog with copy/remove per row, export, share and "delete all" only for a non-empty
 * or unreadable list, with confirmation) and SaveTrackButton (toggles save/remove).
 * Used in the Home header (iconOnly = true, colour primary) and the player.
 */

/**
 * Opens the list of saved songs. On Home it is an icon in the header, in the player a text
 * button next to [SaveTrackButton].
 */
@Composable
fun SavedTracksButton(
    tint: Color = MaterialTheme.colorScheme.primary,
    iconOnly: Boolean = false,
    viewModel: SavedTracksViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    var showList by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val tracks by viewModel.tracks.collectAsStateWithLifecycle()
    val hasError by viewModel.hasError.collectAsStateWithLifecycle()

    // Outside the dialog: the result must arrive even if the dialog was closed meanwhile.
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv"),
    ) { uri -> uri?.let(viewModel::exportTo) }
    LaunchedEffect(viewModel) {
        viewModel.exportResults.collect { written ->
            val message = if (written) R.string.saved_tracks_export_success else R.string.saved_tracks_export_failed
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    if (iconOnly) {
        IconButton(onClick = { showList = true }) {
            Icon(
                imageVector = Icons.Filled.Bookmark,
                contentDescription = stringResource(R.string.saved_tracks_title),
                tint = tint,
            )
        }
    } else {
        TextButton(onClick = { showList = true }) {
            Text(text = stringResource(R.string.saved_tracks_title), color = tint)
        }
    }

    if (showList) {
        AlertDialog(
            onDismissRequest = { showList = false },
            confirmButton = {
                TextButton(onClick = { showList = false }) {
                    Text(stringResource(R.string.saved_tracks_close))
                }
            },
            dismissButton = {
                // Also for a list that can't be read: deleting it is the only way out.
                if (tracks.isNotEmpty() || hasError) {
                    TextButton(onClick = { confirmClear = true }) {
                        Text(stringResource(R.string.saved_tracks_clear))
                    }
                }
            },
            title = { Text(stringResource(R.string.saved_tracks_title)) },
            text = {
                SavedTracksList(
                    tracks = tracks,
                    hasError = hasError,
                    onExport = {
                        try {
                            exportLauncher.launch("radiowave-songs-${LocalDate.now()}.csv")
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, R.string.saved_tracks_export_failed, Toast.LENGTH_SHORT).show()
                        }
                    },
                    onShare = { shareTracks(context, tracks) },
                    onCopy = { track -> copyToClipboard(context, track) },
                    onRemove = { track -> viewModel.remove(track.id) },
                )
            },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearAll()
                        confirmClear = false
                    },
                ) {
                    Text(stringResource(R.string.saved_tracks_clear))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.saved_tracks_close))
                }
            },
            title = { Text(stringResource(R.string.saved_tracks_clear)) },
            text = { Text(stringResource(R.string.saved_tracks_clear_confirm)) },
        )
    }
}

@Composable
private fun SavedTracksList(
    tracks: List<SavedTrack>,
    hasError: Boolean,
    onExport: () -> Unit,
    onShare: () -> Unit,
    onCopy: (SavedTrack) -> Unit,
    onRemove: (SavedTrack) -> Unit,
) {
    LazyColumn {
        item {
            Text(
                text = stringResource(R.string.saved_tracks_explanation, SavedTracksRepository.MAX_TRACKS),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (hasError) {
            item {
                Text(
                    text = stringResource(R.string.saved_tracks_error),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        } else if (tracks.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.saved_tracks_empty),
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
        }
        if (tracks.size >= SavedTracksRepository.MAX_TRACKS) {
            item {
                Text(
                    text = stringResource(R.string.saved_tracks_full, SavedTracksRepository.MAX_TRACKS),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        if (tracks.isNotEmpty()) {
            item {
                // FlowRow: with a large font the two buttons go below each other.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onExport) { Text(stringResource(R.string.saved_tracks_export)) }
                    TextButton(onClick = onShare) { Text(stringResource(R.string.saved_tracks_share)) }
                }
                Text(
                    text = stringResource(R.string.saved_tracks_export_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        items(tracks, key = { track -> track.id }) { track ->
            SavedTrackRow(
                track = track,
                onCopy = { onCopy(track) },
                onRemove = { onRemove(track) },
            )
        }
    }
}

@Composable
private fun SavedTrackRow(
    track: SavedTrack,
    onCopy: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = track.title, style = MaterialTheme.typography.titleSmall)
            track.artist?.let { artist ->
                Text(text = artist, style = MaterialTheme.typography.bodyMedium)
            }
            Text(text = track.stationName, style = MaterialTheme.typography.bodySmall)
        }
        TrackInfo.fromMetadata(track.artist, track.title, stationName = null)?.let { info ->
            MusicSearchIconButton(info)
        }
        IconButton(onClick = onCopy) {
            Icon(
                imageVector = Icons.Filled.ContentCopy,
                contentDescription = stringResource(R.string.saved_tracks_copy),
            )
        }
        IconButton(onClick = onRemove) {
            Icon(
                imageVector = Icons.Filled.DeleteOutline,
                contentDescription = stringResource(R.string.saved_tracks_remove, track.title),
            )
        }
    }
}

/**
 * Android passes shared text between apps in a small buffer (1 MB for everything, two bytes per
 * character, several copies) and crashes the sender beyond it. About 2,000 average songs fit.
 */
private const val MAX_SHARED_TEXT_LENGTH = 70_000

private fun showListFull(context: Context) {
    val message = context.resources.getString(R.string.saved_tracks_full, SavedTracksRepository.MAX_TRACKS)
    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
}

/** The list as plain text through the system share sheet. */
private fun shareTracks(context: Context, tracks: List<SavedTrack>) {
    val text = SavedTracksExport.toText(tracks)
    if (text.length > MAX_SHARED_TEXT_LENGTH) {
        Toast.makeText(context, R.string.saved_tracks_share_too_long, Toast.LENGTH_LONG).show()
        return
    }
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** "Artist — Title" (or just the title) as plain text; the clip label is the title. */
private fun copyToClipboard(context: Context, track: SavedTrack) {
    val text = listOfNotNull(track.artist, track.title).joinToString(" — ")
    context.getSystemService(ClipboardManager::class.java)
        ?.setPrimaryClip(ClipData.newPlainText(track.title, text))
}

/**
 * Player button that bookmarks the current ICY title, or removes the bookmark when this
 * song is already saved. Disabled (38 % alpha) while the station sends no title.
 *
 * [title]/[artist] are the parsed stream metadata the player shows (PlayerState.metadata);
 * matching against existing bookmarks ignores case and surrounding whitespace
 * ([SavedTracksRepository.idOf]).
 */
@Composable
fun SaveTrackButton(
    title: String?,
    artist: String?,
    stationName: String,
    tint: Color,
    viewModel: SavedTracksViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val savedIds by viewModel.savedIds.collectAsStateWithLifecycle()
    val hasError by viewModel.hasError.collectAsStateWithLifecycle()
    val songId = remember(title, artist) { title?.let { SavedTracksRepository.idOf(it, artist) } }
    val savedId = songId?.takeIf { it in savedIds }
    val enabled = !title.isNullOrBlank()
    val color = if (enabled) tint else tint.copy(alpha = 0.38f)

    TextButton(
        onClick = {
            if (savedId != null) {
                viewModel.remove(savedId)
            } else if (title != null) {
                viewModel.save(title, artist, stationName, onListFull = { showListFull(context) })
            }
        },
        enabled = enabled,
    ) {
        Icon(
            imageVector = if (savedId == null) Icons.Outlined.BookmarkBorder else Icons.Filled.Bookmark,
            contentDescription = null,
            tint = color,
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = stringResource(
                when {
                    hasError -> R.string.saved_tracks_error
                    savedId == null -> R.string.saved_tracks_save
                    else -> R.string.saved_tracks_saved
                },
            ),
            color = color,
        )
    }
}

/**
 * Icon-only "Save song" toggle for list rows (recently played in the player): bookmarks the
 * song or removes the bookmark when it is already saved. Same matching as [SaveTrackButton].
 */
@Composable
fun SaveTrackIconButton(
    title: String,
    artist: String?,
    stationName: String,
    viewModel: SavedTracksViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val savedIds by viewModel.savedIds.collectAsStateWithLifecycle()
    val songId = remember(title, artist) { SavedTracksRepository.idOf(title, artist) }
    val savedId = songId?.takeIf { it in savedIds }
    val line = listOfNotNull(artist?.trim()?.takeIf { it.isNotEmpty() }, title.trim()).joinToString(" – ")
    IconButton(
        onClick = {
            if (savedId != null) {
                viewModel.remove(savedId)
            } else {
                viewModel.save(title, artist, stationName, onListFull = { showListFull(context) })
            }
        },
    ) {
        Icon(
            imageVector = if (savedId == null) Icons.Outlined.BookmarkBorder else Icons.Filled.Bookmark,
            contentDescription = stringResource(
                if (savedId == null) R.string.saved_tracks_save_cd else R.string.saved_tracks_remove,
                line,
            ),
        )
    }
}
