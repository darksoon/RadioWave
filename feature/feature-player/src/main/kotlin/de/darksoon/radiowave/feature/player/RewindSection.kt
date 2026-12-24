// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import de.darksoon.radiowave.core.model.RewindState
import de.darksoon.radiowave.core.player.RadioPlayerManager
import de.darksoon.radiowave.core.ui.theme.DarkBackground
import de.darksoon.radiowave.core.ui.theme.RadioAccentLight
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import javax.inject.Inject

/** Rewinding in the full-screen player; the state lives in the player itself. */
@HiltViewModel
class RewindViewModel @Inject constructor(private val playerManager: RadioPlayerManager) : ViewModel() {
    val state: StateFlow<RewindState> = playerManager.rewindState

    fun back() = playerManager.rewindBy(-RewindState.STEP_MS)
    fun forward() = playerManager.rewindBy(RewindState.STEP_MS)
    fun moveTo(broadcastMs: Long) = playerManager.rewindToTime(broadcastMs)
    fun playSong(songId: Long) = playerManager.rewindToSong(songId)
    fun returnToLive() = playerManager.returnToLive()
}

/**
 * Timeline of the last minutes with song marks, 10 s back/forward and "Back to LIVE". Shows
 * nothing while rewinding is off, and says so when this station cannot be rewound.
 */
@Composable
internal fun RewindSection(state: RewindState, viewModel: RewindViewModel, modifier: Modifier = Modifier) {
    when (state.status) {
        RewindState.Status.OFF, RewindState.Status.PREPARING -> Unit
        RewindState.Status.UNSUPPORTED -> RewindHint(stringResource(R.string.player_rewind_unsupported), modifier)
        RewindState.Status.NO_SPACE -> RewindHint(stringResource(R.string.player_rewind_no_space), modifier)
        RewindState.Status.READY -> Column(modifier = modifier.fillMaxWidth()) {
            RewindTimeline(state = state, onMoveTo = viewModel::moveTo, onReturnToLive = viewModel::returnToLive)
            RewindButtons(
                state = state,
                onBack = viewModel::back,
                onForward = viewModel::forward,
                onReturnToLive = viewModel::returnToLive,
            )
        }
    }
}

@Composable
private fun RewindHint(text: String, modifier: Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = Color.White.copy(alpha = 0.7f),
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
private fun RewindTimeline(state: RewindState, onMoveTo: (Long) -> Unit, onReturnToLive: () -> Unit) {
    // While dragging, the thumb follows the finger; the player moves once on release.
    var draggedMs by remember { mutableStateOf<Long?>(null) }
    val lengthMs = (state.liveMs - state.startMs).coerceAtLeast(1_000L)
    val shownMs = (draggedMs ?: state.heardMs).coerceIn(state.startMs, state.startMs + lengthMs)
    val behindMs = if (draggedMs == null) state.behindLiveMs else state.liveMs - shownMs
    val description = stringResource(R.string.player_rewind_position)
    val positionText = if (behindMs > 0L) {
        stringResource(R.string.player_rewind_behind, formatRewindOffset(behindMs))
    } else {
        stringResource(R.string.player_live)
    }

    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        // Offsets, not clock times: a Float cannot hold epoch milliseconds.
        Slider(
            value = (shownMs - state.startMs).toFloat(),
            onValueChange = { draggedMs = state.startMs + it.toLong() },
            onValueChangeFinished = {
                draggedMs?.let { if (state.liveMs - it < LIVE_SNAP_MS) onReturnToLive() else onMoveTo(it) }
                draggedMs = null
            },
            valueRange = 0f..lengthMs.toFloat(),
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = RadioAccentLight,
                inactiveTrackColor = Color.White.copy(alpha = 0.2f),
            ),
            modifier = Modifier.semantics {
                contentDescription = description
                stateDescription = positionText
            },
        )
        Canvas(modifier = Modifier.matchParentSize().padding(horizontal = 4.dp)) {
            state.songs.forEach { song ->
                val fraction = (song.startedAtMs - state.startMs).toFloat() / lengthMs
                if (fraction in 0.01f..0.99f) {
                    drawCircle(
                        color = Color.White,
                        radius = 2.5.dp.toPx(),
                        center = Offset(size.width * fraction, center.y),
                    )
                }
            }
        }
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TimeLabel(rewindTimeLabel(shownMs))
        if (behindMs > 0L) TimeLabel("−" + formatRewindOffset(behindMs), Color.White)
        TimeLabel(rewindTimeLabel(state.liveMs))
    }
}

@Composable
private fun TimeLabel(text: String, color: Color = Color.White.copy(alpha = 0.7f)) {
    Text(text = text, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
}

@Composable
private fun RewindButtons(
    state: RewindState,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReturnToLive: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StepButton(
            icon = Icons.Filled.Replay10,
            description = stringResource(R.string.player_rewind_back),
            enabled = state.canGoBack,
            onClick = onBack,
        )
        // Keeps its place while live, so the two step buttons never move.
        Box(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .padding(horizontal = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (!state.isLive) {
                Button(
                    onClick = onReturnToLive,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = RadioAccentLight,
                        contentColor = DarkBackground,
                    ),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.player_rewind_return_to_live), textAlign = TextAlign.Center)
                }
            }
        }
        StepButton(
            icon = Icons.Filled.Forward10,
            description = stringResource(R.string.player_rewind_forward),
            enabled = !state.isLive,
            onClick = onForward,
        )
    }
}

@Composable
private fun StepButton(icon: ImageVector, description: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = Color.White.copy(alpha = 0.9f),
            disabledContentColor = Color.White.copy(alpha = 0.35f),
        ),
        modifier = Modifier.size(56.dp),
    ) {
        Icon(icon, contentDescription = description, modifier = Modifier.size(32.dp))
    }
}

/** "0:42", "12:34" or "1:02:03". */
internal fun formatRewindOffset(ms: Long): String {
    val seconds = (ms / 1_000L).coerceAtLeast(0L)
    val minutes = seconds / 60 % 60
    val hours = seconds / 3_600
    return if (hours > 0) {
        "%d:%02d:%02d".format(Locale.ROOT, hours, minutes, seconds % 60)
    } else {
        "%d:%02d".format(Locale.ROOT, minutes, seconds % 60)
    }
}

private fun rewindTimeLabel(epochMs: Long): String =
    DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM)
        .withLocale(Locale.getDefault())
        .format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))

/** Letting go this close to the right end means "live". */
private const val LIVE_SNAP_MS = 5_000L
