// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.darksoon.radiowave.core.podcast.model.Podcast

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PodcastLibraryScreen(
    onOpenSearch: () -> Unit,
    onOpenPodcast: (Long) -> Unit,
    onOpenQueue: () -> Unit,
    onOpenPreview: (feedUrl: String?, appleId: Long?, genreId: Int?) -> Unit,
    viewModel: PodcastLibraryViewModel = hiltViewModel(),
    discoverViewModel: PodcastDiscoverViewModel = hiltViewModel(),
) {
    val podcasts by viewModel.podcasts.collectAsStateWithLifecycle()
    val discover by discoverViewModel.state.collectAsStateWithLifecycle()
    val followed by discoverViewModel.followed.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val isAdding by viewModel.isAdding.collectAsStateWithLifecycle()
    val queueSize by viewModel.queueSize.collectAsStateWithLifecycle()
    val cleanupHistory by viewModel.cleanupHistory.collectAsStateWithLifecycle()
    var showCleanupHistory by rememberSaveable { mutableStateOf(false) }
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val resources = LocalResources.current

    LaunchedEffect(viewModel) {
        viewModel.openPodcast.collect { id ->
            showAddDialog = false
            onOpenPodcast(id)
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            snackbarHostState.showSnackbar(messageText(resources, message))
        }
    }
    LaunchedEffect(discoverViewModel) {
        discoverViewModel.targets.collect { target ->
            when (target) {
                is DiscoverTarget.Detail -> onOpenPodcast(target.podcastId)
                is DiscoverTarget.Preview -> onOpenPreview(target.feedUrl, target.appleId, target.genreId)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = viewModel::refreshAll,
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                // No horizontal padding here: the discover rows run edge to edge; other items inset themselves.
                contentPadding = PaddingValues(bottom = MiniPlayerClearance),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item(key = "header") {
                    PodcastTopBar(
                        title = stringResource(R.string.podcasts_title),
                        onBack = null,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                    ) {
                        if (!podcasts.isNullOrEmpty()) {
                            IconButton(onClick = viewModel::refreshAll) {
                                Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.podcasts_refresh_all))
                            }
                        }
                    }
                }
                item(key = "actions") {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    ) {
                        FilledTonalButton(onClick = onOpenSearch, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.podcasts_search_action), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(onClick = { showAddDialog = true }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.RssFeed, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.podcasts_add_rss_action), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (cleanupHistory.unseen > 0) {
                    item(key = "cleanup") {
                        CleanupNotice(
                            removed = cleanupHistory.unseenEntries,
                            onShow = { showCleanupHistory = true },
                            onDismiss = viewModel::dismissCleanupNotice,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                }
                if (queueSize > 0) {
                    item(key = "queue") {
                        UpNextCard(count = queueSize, onClick = onOpenQueue, modifier = Modifier.padding(horizontal = 16.dp))
                    }
                }
                val list = podcasts
                when {
                    list == null -> item(key = "loading") {
                        Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    list.isEmpty() -> item(key = "empty") {
                        EmptyMessage(
                            title = stringResource(R.string.podcasts_empty_title),
                            body = stringResource(R.string.podcasts_empty_body),
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                    else -> {
                        item(key = "yours_title") { DiscoverSectionTitle(stringResource(R.string.podcasts_section_yours)) }
                        items(list, key = { it.id }) { podcast ->
                            PodcastRow(
                                podcast = podcast,
                                onClick = { onOpenPodcast(podcast.id) },
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                    }
                }
                if (list != null) {
                    discoverItems(
                        state = discover,
                        followed = followed,
                        hasPodcasts = list.isNotEmpty(),
                        onSelectGenre = discoverViewModel::selectGenre,
                        onRetry = discoverViewModel::retry,
                        onOpenChart = discoverViewModel::openChart,
                        onOpenPodroll = discoverViewModel::openPodroll,
                        onSuggestionsVisible = discoverViewModel::onSuggestionsVisible,
                    )
                    item(key = "privacy") { PrivacyNote(modifier = Modifier.padding(horizontal = 16.dp)) }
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

    if (showCleanupHistory) {
        CleanupHistoryDialog(
            removed = cleanupHistory.unseenEntries.ifEmpty { cleanupHistory.entries },
            onDismiss = {
                showCleanupHistory = false
                viewModel.dismissCleanupNotice()
            },
        )
    }

    if (showAddDialog) {
        AddRssDialog(
            isAdding = isAdding,
            onAdd = viewModel::addByLink,
            onDismiss = { if (!isAdding) showAddDialog = false },
        )
    }
}

@Composable
private fun UpNextCard(count: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.AutoMirrored.Filled.QueueMusic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = stringResource(R.string.podcasts_queue_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = pluralStringResource(R.plurals.podcasts_queue_count, count, count),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PodcastRow(podcast: Podcast, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            PodcastArtwork(url = podcast.artworkUrl, contentDescription = null, size = 72.dp)
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = podcast.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                podcast.author?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = if (podcast.unplayedCount > 0) {
                        pluralStringResource(R.plurals.podcasts_unplayed_count, podcast.unplayedCount, podcast.unplayedCount)
                    } else {
                        stringResource(R.string.podcasts_all_played)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (podcast.unplayedCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun PrivacyNote(modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.podcasts_privacy_note),
        modifier = modifier.padding(horizontal = 8.dp, vertical = 12.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun AddRssDialog(
    isAdding: Boolean,
    onAdd: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var link by rememberSaveable { mutableStateOf("") }
    val submit = { if (link.isNotBlank() && !isAdding) onAdd(link) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.podcasts_add_rss_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    singleLine = true,
                    enabled = !isAdding,
                    placeholder = { Text(stringResource(R.string.podcasts_add_rss_hint)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (isAdding) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(stringResource(R.string.podcasts_adding), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Text(
                    text = stringResource(R.string.podcasts_privacy_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = submit, enabled = link.isNotBlank() && !isAdding) {
                Text(stringResource(R.string.podcasts_add_rss_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isAdding) {
                Text(stringResource(R.string.podcasts_cancel))
            }
        },
    )
}
