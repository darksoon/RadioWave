// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.darksoon.radiowave.core.podcast.data.EpisodeQueue
import de.darksoon.radiowave.core.podcast.model.QueuedEpisode
import de.darksoon.radiowave.core.podcast.playback.PodcastPlayer
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class EpisodeQueueViewModel @Inject constructor(
    private val queue: EpisodeQueue,
    private val player: PodcastPlayer,
) : ViewModel() {

    val episodes: StateFlow<List<QueuedEpisode>?> = queue.episodes
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val autoContinue: StateFlow<Boolean> = queue.autoContinue

    fun setAutoContinue(enabled: Boolean) = queue.setAutoContinue(enabled)
    fun play(episodeId: Long) = player.play(episodeId)

    fun moveUp(episodeId: Long) {
        viewModelScope.launch { queue.moveUp(episodeId) }
    }

    fun moveDown(episodeId: Long) {
        viewModelScope.launch { queue.moveDown(episodeId) }
    }

    fun remove(episodeId: Long) {
        viewModelScope.launch { queue.remove(episodeId) }
    }

    fun clear() {
        viewModelScope.launch { queue.clear() }
    }
}

/** "Up next": the episodes in the order they will play. A tap plays one right away. */
@Composable
fun EpisodeQueueScreen(
    onBack: () -> Unit,
    viewModel: EpisodeQueueViewModel = hiltViewModel(),
) {
    val episodes by viewModel.episodes.collectAsStateWithLifecycle()
    val autoContinue by viewModel.autoContinue.collectAsStateWithLifecycle()
    var confirmClear by rememberSaveable { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = MiniPlayerClearance),
    ) {
        item(key = "bar") {
            PodcastTopBar(title = stringResource(R.string.podcasts_queue_title), onBack = onBack) {
                if (!episodes.isNullOrEmpty()) {
                    IconButton(onClick = { confirmClear = true }) {
                        Icon(Icons.Filled.DeleteSweep, contentDescription = stringResource(R.string.podcasts_queue_clear))
                    }
                }
            }
        }
        item(key = "auto") {
            AutoContinueRow(checked = autoContinue, onCheckedChange = viewModel::setAutoContinue)
        }
        val list = episodes ?: return@LazyColumn
        if (list.isEmpty()) {
            item(key = "empty") {
                EmptyMessage(
                    title = stringResource(R.string.podcasts_queue_empty_title),
                    body = stringResource(R.string.podcasts_queue_empty_body),
                )
            }
        }
        itemsIndexed(list, key = { _, queued -> queued.episode.id }) { index, queued ->
            val id = queued.episode.id
            QueueRow(
                queued = queued,
                canMoveUp = index > 0,
                canMoveDown = index < list.lastIndex,
                onPlay = { viewModel.play(id) },
                onMoveUp = { viewModel.moveUp(id) },
                onMoveDown = { viewModel.moveDown(id) },
                onRemove = { viewModel.remove(id) },
                modifier = Modifier.animateItem(),
            )
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.podcasts_queue_clear_title)) },
            text = { Text(stringResource(R.string.podcasts_queue_clear_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    viewModel.clear()
                }) { Text(stringResource(R.string.podcasts_queue_clear)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.podcasts_cancel)) }
            },
        )
    }
}

@Composable
private fun AutoContinueRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.podcasts_queue_auto_title), style = MaterialTheme.typography.titleSmall)
            Text(
                text = stringResource(R.string.podcasts_queue_auto_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun QueueRow(
    queued: QueuedEpisode,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onPlay: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val episode = queued.episode
    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(
                    onClickLabel = stringResource(R.string.podcasts_play_episode, episode.title),
                    onClick = onPlay,
                )
                .padding(start = 16.dp, end = 4.dp, top = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PodcastArtwork(url = queued.artworkUrl, contentDescription = null, size = 56.dp)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = episode.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listOfNotNull(
                        queued.podcastTitle,
                        episode.durationMs?.let { formatDuration(it) },
                        downloadStatusText(episode.download),
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onRemove) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(R.string.podcasts_queue_remove_episode, episode.title),
                )
            }
        }
        // Own line, so title and buttons keep their size with large text.
        Row(modifier = Modifier.padding(start = 72.dp, bottom = 4.dp)) {
            IconButton(onClick = onMoveUp, enabled = canMoveUp) {
                Icon(
                    Icons.Filled.KeyboardArrowUp,
                    contentDescription = stringResource(R.string.podcasts_queue_move_up, episode.title),
                )
            }
            IconButton(onClick = onMoveDown, enabled = canMoveDown) {
                Icon(
                    Icons.Filled.KeyboardArrowDown,
                    contentDescription = stringResource(R.string.podcasts_queue_move_down, episode.title),
                )
            }
        }
        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
    }
}
