// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.darksoon.radiowave.core.podcast.model.DownloadStatus
import de.darksoon.radiowave.core.podcast.model.Episode
import de.darksoon.radiowave.core.podcast.model.EpisodeStatus
import de.darksoon.radiowave.core.podcast.model.Podcast

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PodcastDetailScreen(
    onBack: () -> Unit,
    onOpenPlayer: () -> Unit,
    viewModel: PodcastDetailViewModel = hiltViewModel(),
    playbackViewModel: PodcastPlaybackViewModel = hiltViewModel(),
) {
    val podcast by viewModel.podcast.collectAsStateWithLifecycle()
    val episodes by viewModel.episodes.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val queuedIds by viewModel.queuedIds.collectAsStateWithLifecycle()
    val playback by playbackViewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val resources = LocalResources.current
    var showMenu by remember { mutableStateOf(false) }
    var confirmUnsubscribe by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbarHostState.showSnackbar(messageText(resources, it)) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = viewModel::refresh,
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = MiniPlayerClearance),
            ) {
                item(key = "bar") {
                    PodcastTopBar(title = "", onBack = onBack) {
                        IconButton(onClick = viewModel::refresh) {
                            Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.podcasts_refresh))
                        }
                        Box {
                            IconButton(onClick = { showMenu = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.podcasts_more))
                            }
                            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                val autoDownload = podcast?.autoDownload == true
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.podcasts_auto_download)) },
                                    trailingIcon = {
                                        Checkbox(checked = autoDownload, onCheckedChange = null)
                                    },
                                    modifier = Modifier.semantics(mergeDescendants = true) {
                                        toggleableState = ToggleableState(autoDownload)
                                    },
                                    onClick = {
                                        showMenu = false
                                        viewModel.setAutoDownload(!autoDownload)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.podcasts_unsubscribe)) },
                                    onClick = {
                                        showMenu = false
                                        confirmUnsubscribe = true
                                    },
                                )
                            }
                        }
                    }
                }
                podcast?.let { current ->
                    item(key = "header") { PodcastHeader(current) }
                }
                val list = episodes
                when {
                    list == null -> item(key = "loading") {
                        Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    list.isEmpty() -> item(key = "empty") {
                        Text(
                            text = stringResource(R.string.podcasts_no_episodes),
                            modifier = Modifier.padding(24.dp),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                    else -> items(list, key = { it.id }) { episode ->
                        val isCurrent = playback.episode?.id == episode.id
                        EpisodeRow(
                            episode = episode,
                            isCurrent = isCurrent,
                            isPlaying = isCurrent && playback.isPlaying,
                            isBuffering = isCurrent && playback.isBuffering,
                            onPlayPause = {
                                if (isCurrent) playbackViewModel.togglePlayPause() else playbackViewModel.play(episode.id)
                            },
                            onOpen = {
                                if (!isCurrent) playbackViewModel.play(episode.id)
                                onOpenPlayer()
                            },
                            onSetPlayed = { played -> viewModel.setPlayed(episode.id, played) },
                            onDownload = { viewModel.download(episode.id) },
                            onDeleteDownload = { viewModel.deleteDownload(episode.id) },
                            isQueued = episode.id in queuedIds,
                            onPlayNext = { viewModel.playNext(episode.id) },
                            onPlayLast = { viewModel.playLast(episode.id) },
                            onRemoveFromQueue = { viewModel.removeFromQueue(episode.id) },
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                    }
                }
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = MiniPlayerClearance),
        )
    }

    if (confirmUnsubscribe) {
        AlertDialog(
            onDismissRequest = { confirmUnsubscribe = false },
            title = { Text(stringResource(R.string.podcasts_unsubscribe_title)) },
            text = { Text(stringResource(R.string.podcasts_unsubscribe_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnsubscribe = false
                    viewModel.unsubscribe(onDone = onBack)
                }) { Text(stringResource(R.string.podcasts_unsubscribe)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnsubscribe = false }) { Text(stringResource(R.string.podcasts_cancel)) }
            },
        )
    }
}

@Composable
private fun PodcastHeader(podcast: Podcast) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PodcastArtwork(url = podcast.artworkUrl, contentDescription = null, size = 120.dp, cornerRadius = 18.dp)
            Spacer(Modifier.width(16.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = podcast.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                podcast.author?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                podcast.lastRefreshedAtMs?.let {
                    Text(
                        text = stringResource(R.string.podcasts_last_updated, formatDate(it)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        podcast.description?.let { description ->
            Column(modifier = Modifier.animateContentSize()) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = { expanded = !expanded }) {
                    Text(stringResource(if (expanded) R.string.podcasts_show_less else R.string.podcasts_show_more))
                }
            }
        }
    }
}

@Composable
private fun EpisodeRow(
    episode: Episode,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isBuffering: Boolean,
    onPlayPause: () -> Unit,
    onOpen: () -> Unit,
    onSetPlayed: (Boolean) -> Unit,
    onDownload: () -> Unit,
    onDeleteDownload: () -> Unit,
    isQueued: Boolean,
    onPlayNext: () -> Unit,
    onPlayLast: () -> Unit,
    onRemoveFromQueue: () -> Unit,
) {
    var showMenu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val dimmed = episode.status == EpisodeStatus.PLAYED && !isCurrent
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val meta = listOfNotNull(
                episode.publishedAtMs?.let(::formatDate),
                episode.durationMs?.let { formatDuration(it) },
                downloadStatusText(episode.download),
                if (isQueued) stringResource(R.string.podcasts_queue_title) else null,
            ).joinToString(" · ")
            Row(verticalAlignment = Alignment.CenterVertically) {
                when (episode.status) {
                    EpisodeStatus.NEW -> StatusBadge(stringResource(R.string.podcasts_episode_new))
                    EpisodeStatus.PLAYED -> Icon(
                        Icons.Filled.CheckCircle,
                        contentDescription = stringResource(R.string.podcasts_episode_played),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                    EpisodeStatus.IN_PROGRESS -> Unit
                }
                if (episode.status != EpisodeStatus.IN_PROGRESS) Spacer(Modifier.width(6.dp))
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = episode.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (dimmed) FontWeight.Normal else FontWeight.SemiBold,
                color = if (dimmed) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            episode.description?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val progress = episode.progress
            if (episode.status == EpisodeStatus.IN_PROGRESS && progress != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .width(96.dp)
                            .height(4.dp),
                        drawStopIndicator = {},
                    )
                    Spacer(Modifier.width(8.dp))
                    val remaining = (episode.durationMs ?: 0L) - episode.positionMs
                    Text(
                        text = stringResource(R.string.podcasts_episode_remaining, formatDuration(remaining)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
        val playLabel = stringResource(R.string.podcasts_play_episode, episode.title)
        DownloadIconButton(
            download = episode.download,
            episodeTitle = episode.title,
            onDownload = onDownload,
            onCancel = onDeleteDownload,
            onRequestDelete = { confirmDelete = true },
        )
        PlayPauseIconButton(
            isPlaying = isPlaying,
            isBuffering = isBuffering,
            onClick = onPlayPause,
            modifier = Modifier.semantics { if (!isPlaying) contentDescription = playLabel },
        )
        Box {
            IconButton(onClick = { showMenu = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.podcasts_more))
            }
            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                val menuItem: @Composable (Int, () -> Unit) -> Unit = { label, action ->
                    DropdownMenuItem(
                        text = { Text(stringResource(label)) },
                        onClick = {
                            showMenu = false
                            action()
                        },
                    )
                }
                if (!isCurrent) {
                    menuItem(R.string.podcasts_queue_add_first, onPlayNext)
                    if (isQueued) {
                        menuItem(R.string.podcasts_queue_remove, onRemoveFromQueue)
                    } else {
                        menuItem(R.string.podcasts_queue_add_last, onPlayLast)
                    }
                }
                DropdownMenuItem(
                    text = {
                        Text(stringResource(if (episode.played) R.string.podcasts_mark_unplayed else R.string.podcasts_mark_played))
                    },
                    onClick = {
                        showMenu = false
                        onSetPlayed(!episode.played)
                    },
                )
                if (episode.download.status == DownloadStatus.COMPLETED) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.podcasts_download_delete)) },
                        onClick = {
                            showMenu = false
                            confirmDelete = true
                        },
                    )
                }
            }
        }
    }
    if (confirmDelete) {
        DeleteDownloadDialog(
            onConfirm = {
                confirmDelete = false
                onDeleteDownload()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun StatusBadge(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
