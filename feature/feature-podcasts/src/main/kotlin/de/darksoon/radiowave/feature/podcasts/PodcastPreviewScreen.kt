// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.darksoon.radiowave.core.podcast.feed.ParsedEpisode

/** A show before following it (from the charts, suggestions or the search). */
@Composable
fun PodcastPreviewScreen(
    onBack: () -> Unit,
    onOpenPodcast: (Long) -> Unit,
    viewModel: PodcastPreviewViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val resources = LocalResources.current

    LaunchedEffect(viewModel) { viewModel.openPodcast.collect { onOpenPodcast(it) } }
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbarHostState.showSnackbar(messageText(resources, it)) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = MiniPlayerClearance),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "header") {
                PodcastTopBar(title = state.title ?: stringResource(R.string.podcasts_preview_title), onBack = onBack)
            }
            val error = state.error
            when {
                state.isLoading -> item(key = "loading") {
                    val loading = stringResource(R.string.podcasts_preview_loading)
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(48.dp).semantics { contentDescription = loading },
                        contentAlignment = Alignment.Center,
                    ) { CircularProgressIndicator() }
                }
                error != null -> item(key = "error") {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(messageText(resources, error), style = MaterialTheme.typography.bodyLarge)
                        TextButton(onClick = viewModel::retry) { Text(stringResource(R.string.podcasts_discover_retry)) }
                    }
                }
                else -> {
                    item(key = "show") { PreviewHeader(state = state, onFollow = viewModel::follow) }
                    if (state.episodes.isNotEmpty()) {
                        item(key = "episodes_title") {
                            Text(
                                text = stringResource(R.string.podcasts_preview_latest),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 12.dp, start = 4.dp),
                            )
                        }
                        itemsIndexed(state.episodes, key = { index, episode -> "$index-${episode.guid}" }) { index, episode ->
                            if (index > 0) HorizontalDivider()
                            PreviewEpisodeRow(episode)
                        }
                    }
                    item(key = "privacy") { PrivacyNote() }
                }
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = MiniPlayerClearance),
        )
    }
}

@Composable
private fun PreviewHeader(state: PodcastPreviewUiState, onFollow: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PodcastArtwork(url = state.artworkUrl, contentDescription = null, size = 128.dp, cornerRadius = 18.dp)
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = state.title.orEmpty(),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                state.author?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        val following = stringResource(R.string.podcasts_preview_following)
        Button(
            onClick = onFollow,
            enabled = !state.isSubscribing,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .semantics { if (state.isSubscribing) contentDescription = following },
        ) {
            if (state.isSubscribing) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.podcasts_subscribe), style = MaterialTheme.typography.titleMedium)
            }
        }
        Text(
            text = stringResource(R.string.podcasts_preview_follow_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        state.description?.let { description ->
            Column(modifier = Modifier.animateContentSize()) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = if (expanded) Int.MAX_VALUE else 5,
                    overflow = TextOverflow.Ellipsis,
                )
                if (description.length > 240) {
                    TextButton(onClick = { expanded = !expanded }) {
                        Text(stringResource(if (expanded) R.string.podcasts_show_less else R.string.podcasts_show_more))
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewEpisodeRow(episode: ParsedEpisode) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp, horizontal = 4.dp)) {
        Text(
            text = episode.title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val meta = listOfNotNull(
            episode.publishedAtMs?.let { formatDate(it) },
            episode.durationMs?.let { formatDuration(it) },
        ).joinToString(" · ")
        if (meta.isNotEmpty()) {
            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
