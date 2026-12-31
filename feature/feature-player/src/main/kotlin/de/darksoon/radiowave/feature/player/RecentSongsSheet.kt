// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.darksoon.radiowave.core.model.SongHistoryEntry
import de.darksoon.radiowave.feature.savedtracks.MusicSearchIconButton
import de.darksoon.radiowave.feature.savedtracks.SaveTrackIconButton
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * Player button "Recently played": opens a bottom sheet with the song history of the current
 * station (newest first) — time, artist/title, Spotify search and "Save song" per row.
 * Everything comes from the local database; nothing is loaded from the network.
 */
@Composable
fun RecentSongsButton(
    stationUuid: String,
    stationName: String,
    tint: Color,
) {
    var showSheet by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { showSheet = true }) {
        Icon(imageVector = Icons.Filled.History, contentDescription = null, tint = tint)
        Spacer(modifier = Modifier.width(6.dp))
        Text(text = stringResource(R.string.player_recent_songs), color = tint)
    }
    if (showSheet) {
        RecentSongsSheet(
            stationUuid = stationUuid,
            stationName = stationName,
            onDismiss = { showSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RecentSongsSheet(
    stationUuid: String,
    stationName: String,
    onDismiss: () -> Unit,
    viewModel: SongHistoryViewModel = hiltViewModel(),
) {
    LaunchedEffect(stationUuid) { viewModel.showStation(stationUuid) }
    val entries by viewModel.entries.collectAsStateWithLifecycle()
    val enabled by viewModel.historyEnabled.collectAsStateWithLifecycle()
    val visibleEntries = entries.filter { it.stationUuid == stationUuid }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp),
        ) {
            Text(
                text = stringResource(R.string.player_recent_songs),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stationName,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(8.dp))
            when {
                visibleEntries.isNotEmpty() -> RecentSongsList(
                    entries = visibleEntries,
                    stationName = stationName,
                    // Long lists scroll inside the sheet; the hint below stays visible.
                    modifier = Modifier.weight(1f, fill = false),
                )
                enabled -> EmptyHint(stringResource(R.string.player_recent_songs_empty))
                else -> EmptyHint(stringResource(R.string.player_recent_songs_disabled))
            }
            if (visibleEntries.isNotEmpty() && !enabled) {
                EmptyHint(stringResource(R.string.player_recent_songs_disabled))
            }
            Text(
                text = stringResource(R.string.player_recent_songs_local_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun RecentSongsList(
    entries: List<SongHistoryEntry>,
    stationName: String,
    modifier: Modifier = Modifier,
) {
    val zone = remember { ZoneId.systemDefault() }
    val locale = Locale.getDefault()
    val today = remember(zone, entries) { java.time.LocalDate.now(zone) }
    LazyColumn(modifier = modifier.fillMaxWidth()) {
        items(entries, key = { it.id }) { entry ->
            RecentSongRow(
                entry = entry,
                timeLabel = songHistoryTimeLabel(entry.playedAt, today, zone, locale),
                stationName = stationName,
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        }
    }
}

@Composable
private fun RecentSongRow(entry: SongHistoryEntry, timeLabel: String, stationName: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = timeLabel,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(min = 44.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            entry.trackInfo?.artist?.let { artist ->
                Text(
                    text = artist,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        entry.trackInfo?.let { track -> MusicSearchIconButton(track) }
        SaveTrackIconButton(
            title = entry.title,
            artist = entry.trackInfo?.artist,
            stationName = stationName,
        )
    }
}

@Composable
private fun EmptyHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(vertical = 16.dp),
    )
}

/**
 * Time column of the "Recently played" list: only the time for today ("14:05" / "2:05 PM"),
 * date and time for older entries — both in the user's locale.
 */
internal fun songHistoryTimeLabel(
    playedAt: Long,
    today: java.time.LocalDate,
    zone: ZoneId,
    locale: Locale,
): String {
    val played = Instant.ofEpochMilli(playedAt).atZone(zone)
    val formatter = if (played.toLocalDate() == today) {
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
    } else {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
    }
    return played.format(formatter.withLocale(locale))
}
