// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** "1:02:03" / "12:34" for the player's time labels. */
internal fun formatClock(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1000)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
    }
}

/** "1 h 5 min" / "45 min" for episode lengths. */
@Composable
internal fun formatDuration(ms: Long): String {
    val totalMinutes = ((ms + 30_000) / 60_000).toInt().coerceAtLeast(1)
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) {
        stringResource(R.string.podcasts_duration_hours_minutes, hours, minutes)
    } else {
        stringResource(R.string.podcasts_duration_minutes, minutes)
    }
}

internal fun formatDate(epochMs: Long): String =
    DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(epochMs))

internal fun formatSpeed(speed: Float): String =
    if (speed % 1f == 0f) String.format(Locale.getDefault(), "%.1f", speed)
    else String.format(Locale.getDefault(), "%.2f", speed).trimEnd('0')
