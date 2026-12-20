// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.os.SystemClock
import de.darksoon.radiowave.core.player.SleepTimerMode
import de.darksoon.radiowave.core.podcast.playback.PodcastPlaybackError
import de.darksoon.radiowave.core.podcast.playback.PodcastPlaybackState
import de.darksoon.radiowave.core.podcast.playback.PodcastPlayer

/** Full-screen episode player: cover, seek bar, ±15/30 s, play/pause and speed. */
@Composable
fun EpisodePlayerScreen(
    onBack: () -> Unit,
    viewModel: PodcastPlaybackViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val episode = state.episode

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PodcastTopBar(title = state.podcastTitle.orEmpty(), onBack = onBack)
        if (episode == null) {
            Text(
                text = stringResource(R.string.podcasts_nothing_playing),
                modifier = Modifier.padding(32.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
        } else {
            EpisodePlayerContent(state = state, viewModel = viewModel)
        }
    }
}

@Composable
private fun EpisodePlayerContent(
    state: PodcastPlaybackState,
    viewModel: PodcastPlaybackViewModel,
) {
    val episode = state.episode ?: return
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(8.dp))
            PodcastArtwork(
                url = state.artworkUrl,
                contentDescription = null,
                size = 280.dp,
                cornerRadius = 28.dp,
            )
            Text(
                text = episode.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            state.error?.let { error ->
                Text(
                    text = stringResource(
                        when (error) {
                            PodcastPlaybackError.MOBILE_DATA_BLOCKED -> R.string.podcasts_error_mobile_data
                            PodcastPlaybackError.SOURCE, PodcastPlaybackError.UNKNOWN -> R.string.podcasts_error_playback
                        },
                    ),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            }
            SeekBar(
                positionMs = state.positionMs,
                durationMs = state.durationMs,
                onSeek = viewModel::seekTo,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = viewModel::skipBack, modifier = Modifier.size(64.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Filled.Replay,
                            contentDescription = stringResource(R.string.podcasts_skip_back),
                            modifier = Modifier.size(40.dp),
                        )
                        Text("15", fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                FilledIconButton(
                    onClick = viewModel::togglePlayPause,
                    modifier = Modifier.size(84.dp),
                ) {
                    if (state.isBuffering && !state.isPlaying) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(32.dp),
                            strokeWidth = 3.dp,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    } else {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = stringResource(
                                if (state.isPlaying) R.string.podcasts_pause else R.string.podcasts_play,
                            ),
                            modifier = Modifier.size(44.dp),
                        )
                    }
                }
                IconButton(onClick = viewModel::skipForward, modifier = Modifier.size(64.dp)) {
                    Icon(
                        Icons.Filled.Forward30,
                        contentDescription = stringResource(R.string.podcasts_skip_forward),
                        modifier = Modifier.size(40.dp),
                    )
                }
            }
            SpeedSelector(speed = state.speed, onSpeed = viewModel::setSpeed)
            val sleepTimerMode by viewModel.sleepTimerMode.collectAsStateWithLifecycle()
            val sleepTimerEndsAt by viewModel.sleepTimerEndsAtElapsedMs.collectAsStateWithLifecycle()
            SleepTimerButton(
                mode = sleepTimerMode,
                endsAtElapsedMs = sleepTimerEndsAt,
                episodePlaying = state.isPlaying || state.isBuffering,
                onMinutes = viewModel::setSleepTimer,
                onEpisodeEnd = viewModel::setSleepTimerUntilEpisodeEnd,
                onOff = { viewModel.setSleepTimer(null) },
            )
            TextButton(onClick = viewModel::markPlayed) {
                Icon(Icons.Filled.DoneAll, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.podcasts_mark_played), modifier = Modifier.padding(start = 8.dp))
            }
            episode.description?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(24.dp))
        }
}

@Composable
private fun SeekBar(positionMs: Long, durationMs: Long?, onSeek: (Long) -> Unit) {
    val duration = durationMs?.takeIf { it > 0 }
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    val fraction = if (duration == null) 0f else (positionMs.toFloat() / duration).coerceIn(0f, 1f)
    Column(modifier = Modifier.fillMaxWidth()) {
        Slider(
            value = if (dragging) dragFraction else fraction,
            onValueChange = {
                dragging = true
                dragFraction = it
            },
            onValueChangeFinished = {
                if (duration != null) onSeek((dragFraction * duration).toLong())
                dragging = false
            },
            enabled = duration != null,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val shownPosition = if (dragging && duration != null) (dragFraction * duration).toLong() else positionMs
            Text(formatClock(shownPosition), style = MaterialTheme.typography.labelMedium)
            Text(
                text = duration?.let { "-" + formatClock(it - shownPosition) } ?: "--:--",
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeedSelector(speed: Float, onSpeed: (Float) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.podcasts_speed),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            PodcastPlayer.SPEEDS.forEach { option ->
                FilterChip(
                    selected = kotlin.math.abs(option - speed) < 0.01f,
                    onClick = { onSpeed(option) },
                    label = { Text(stringResource(R.string.podcasts_speed_value, formatSpeed(option))) },
                )
            }
        }
    }
}

/** Sleep timer of the episode player: fixed durations or "until the end of the episode". */
@Composable
private fun SleepTimerButton(
    mode: SleepTimerMode?,
    endsAtElapsedMs: Long?,
    episodePlaying: Boolean,
    onMinutes: (Int) -> Unit,
    onEpisodeEnd: () -> Unit,
    onOff: () -> Unit,
) {
    var showDialog by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(endsAtElapsedMs) {
        while (endsAtElapsedMs != null) {
            now = SystemClock.elapsedRealtime()
            kotlinx.coroutines.delay(1_000L)
        }
    }
    val label = when {
        mode == SleepTimerMode.END_OF_EPISODE -> stringResource(R.string.podcasts_sleep_active_episode_end)
        endsAtElapsedMs != null -> stringResource(
            R.string.podcasts_sleep_active,
            formatClock((endsAtElapsedMs - now).coerceAtLeast(0L)),
        )
        else -> stringResource(R.string.podcasts_sleep_timer)
    }
    TextButton(onClick = { showDialog = true }) {
        Icon(Icons.Filled.Bedtime, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(label, modifier = Modifier.padding(start = 8.dp))
    }
    if (!showDialog) return
    val choose: (() -> Unit) -> Unit = { action ->
        action()
        showDialog = false
    }
    AlertDialog(
        onDismissRequest = { showDialog = false },
        title = { Text(stringResource(R.string.podcasts_sleep_timer)) },
        text = {
            Column {
                SLEEP_MINUTES.forEach { minutes ->
                    TextButton(onClick = { choose { onMinutes(minutes) } }, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            pluralStringResource(R.plurals.podcasts_sleep_minutes, minutes, minutes),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                // Only offered while the episode plays; pausing it drops this timer.
                if (episodePlaying) {
                    TextButton(onClick = { choose(onEpisodeEnd) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.podcasts_sleep_episode_end), modifier = Modifier.fillMaxWidth())
                    }
                }
                if (mode != null) {
                    TextButton(onClick = { choose(onOff) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.podcasts_sleep_off), modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { showDialog = false }) { Text(stringResource(R.string.podcasts_cancel)) }
        },
    )
}

private val SLEEP_MINUTES = listOf(15, 30, 60, 90)
