// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.os.SystemClock
import de.darksoon.radiowave.core.player.SleepTimerMode
import de.darksoon.radiowave.core.podcast.chapters.ChapterParser
import de.darksoon.radiowave.core.podcast.model.Chapter
import de.darksoon.radiowave.core.podcast.model.DownloadStatus
import de.darksoon.radiowave.core.podcast.model.EpisodeDownload
import de.darksoon.radiowave.core.podcast.model.QueuedEpisode
import de.darksoon.radiowave.core.podcast.playback.PodcastPlaybackError
import de.darksoon.radiowave.core.podcast.playback.PodcastPlaybackState
import de.darksoon.radiowave.core.podcast.playback.PodcastPlayer

/** Full-screen episode player: cover, seek bar, ±15/30 s, play/pause and speed. */
@Composable
fun EpisodePlayerScreen(
    onBack: () -> Unit,
    onOpenQueue: () -> Unit,
    viewModel: PodcastPlaybackViewModel = hiltViewModel(),
    extras: EpisodeExtrasViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val episode = state.episode
    val snackbarHostState = remember { SnackbarHostState() }
    val resources = LocalResources.current

    LaunchedEffect(extras) {
        extras.messages.collect { snackbarHostState.showSnackbar(messageText(resources, it)) }
    }

    Box(modifier = Modifier.fillMaxSize()) {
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
                EpisodePlayerContent(state = state, viewModel = viewModel, extras = extras, onOpenQueue = onOpenQueue)
            }
        }
        SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EpisodePlayerContent(
    state: PodcastPlaybackState,
    viewModel: PodcastPlaybackViewModel,
    extras: EpisodeExtrasViewModel,
    onOpenQueue: () -> Unit,
) {
    val episode = state.episode ?: return
    val nextEpisode by viewModel.nextEpisode.collectAsStateWithLifecycle()
    val liveEpisode by extras.episode.collectAsStateWithLifecycle()
    val chaptersState by extras.chapters.collectAsStateWithLifecycle()
    // The player knows the real length: marks after the end (wrong feed data) are dropped.
    val chapters = remember(chaptersState.chapters, state.durationMs) {
        ChapterParser.withinDuration(chaptersState.chapters, state.durationMs)
    }
    val currentChapter = ChapterParser.indexAt(chapters, state.positionMs)
    var confirmDelete by remember { mutableStateOf(false) }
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
            chapters.getOrNull(currentChapter)?.let { chapter ->
                Text(
                    text = chapterLabel(chapter, currentChapter),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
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
            nextEpisode?.let { next ->
                UpNextRow(next = next, onOpen = onOpenQueue, onPlay = viewModel::playNextEpisode)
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
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.Center,
            ) {
                val download = liveEpisode?.takeIf { it.id == episode.id }?.download ?: episode.download
                EpisodeDownloadButton(
                    download = download,
                    onDownload = extras::download,
                    onCancel = extras::deleteDownload,
                    onRequestDelete = { confirmDelete = true },
                )
                TextButton(onClick = viewModel::markPlayed) {
                    Icon(Icons.Filled.DoneAll, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.podcasts_mark_played), modifier = Modifier.padding(start = 8.dp))
                }
            }
            if (chaptersState.loading) {
                Text(
                    text = stringResource(R.string.podcasts_chapters_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (chapters.isNotEmpty()) {
                ChapterList(
                    chapters = chapters,
                    currentIndex = currentChapter,
                    onSeek = { viewModel.seekTo(it.startMs) },
                )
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
    if (confirmDelete) {
        DeleteDownloadDialog(
            onConfirm = {
                confirmDelete = false
                extras.deleteDownload()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

/** The episode that plays after this one; opens the list, the button goes there right away. */
@Composable
private fun UpNextRow(next: QueuedEpisode, onOpen: () -> Unit, onPlay: () -> Unit) {
    Surface(
        onClick = onOpen,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.podcasts_queue_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = next.episode.title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onPlay) {
                Icon(Icons.Filled.SkipNext, contentDescription = stringResource(R.string.podcasts_queue_play_next))
            }
        }
    }
}

/** Download state as a labelled button under the player controls. */
@Composable
private fun EpisodeDownloadButton(
    download: EpisodeDownload,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val label = downloadStatusText(download) ?: stringResource(R.string.podcasts_download)
    val (icon, onClick) = when (download.status) {
        DownloadStatus.NONE, DownloadStatus.FAILED -> Icons.Outlined.Download to onDownload
        DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING -> Icons.Filled.Close to onCancel
        DownloadStatus.COMPLETED -> Icons.Filled.DownloadDone to onRequestDelete
    }
    val actionLabel = stringResource(
        when (download.status) {
            DownloadStatus.NONE -> R.string.podcasts_download
            DownloadStatus.FAILED -> R.string.podcasts_download_retry
            DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING -> R.string.podcasts_download_cancel
            DownloadStatus.COMPLETED -> R.string.podcasts_download_delete
        },
    )
    TextButton(
        onClick = onClick,
        modifier = Modifier.semantics { onClick(label = actionLabel, action = null) },
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(label, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun chapterLabel(chapter: Chapter, index: Int): String =
    chapter.title.ifBlank { stringResource(R.string.podcasts_chapter_number, index + 1) }

/** Chapter marks; the playing one is highlighted, a tap jumps to its start. */
@Composable
private fun ChapterList(chapters: List<Chapter>, currentIndex: Int, onSeek: (Chapter) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.podcasts_chapters),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .padding(bottom = 4.dp)
                .semantics { heading() },
        )
        chapters.forEachIndexed { index, chapter ->
            val title = chapterLabel(chapter, index)
            val time = formatClock(chapter.startMs)
            val playing = index == currentIndex
            val jumpLabel = stringResource(R.string.podcasts_chapter_jump, title, time)
            val playingLabel = stringResource(R.string.podcasts_chapter_playing)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (playing) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                    .clickable(onClickLabel = jumpLabel) { onSeek(chapter) }
                    .semantics { if (playing) stateDescription = playingLabel }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = time,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.widthIn(min = 56.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (playing) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (playing) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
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
