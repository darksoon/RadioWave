// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.stats

import android.content.res.Resources
import de.darksoon.radiowave.core.model.ListeningPeriod
import de.darksoon.radiowave.core.model.ListeningStats

private const val MINUTE_MS = 60_000L
private const val SHARED_ENTRIES = 3

/** "12 h 5 min", "34 min" or "less than 1 min". */
internal fun durationText(resources: Resources, durationMs: Long): String {
    val totalMinutes = durationMs / MINUTE_MS
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return when {
        hours > 0 -> resources.getString(R.string.stats_hours_minutes, hours, minutes)
        minutes > 0 || durationMs == 0L -> resources.getString(R.string.stats_minutes, minutes)
        else -> resources.getString(R.string.stats_under_a_minute)
    }
}

internal fun periodLabel(period: ListeningPeriod): Int = when (period) {
    ListeningPeriod.WEEK -> R.string.stats_period_week
    ListeningPeriod.MONTH -> R.string.stats_period_month
    ListeningPeriod.YEAR -> R.string.stats_period_year
    ListeningPeriod.ALL -> R.string.stats_period_all
}

/** Plain-text summary, only built when the user taps "Share". */
internal fun shareText(resources: Resources, period: ListeningPeriod, stats: ListeningStats): String {
    val headline = resources.getString(
        when (period) {
            ListeningPeriod.WEEK -> R.string.stats_share_week
            ListeningPeriod.MONTH -> R.string.stats_share_month
            ListeningPeriod.YEAR -> R.string.stats_share_year
            ListeningPeriod.ALL -> R.string.stats_share_all
        },
        durationText(resources, stats.totalMs),
    )
    fun section(title: Int, lines: List<String>): String? =
        lines.take(SHARED_ENTRIES)
            .mapIndexed { index, line -> "${index + 1}. $line" }
            .takeIf { it.isNotEmpty() }
            ?.joinToString(separator = "\n", prefix = resources.getString(title) + "\n")
    return listOfNotNull(
        headline,
        section(
            R.string.stats_top_stations,
            stats.stations.map { "${it.name} (${durationText(resources, it.listenedMs)})" },
        ),
        section(R.string.stats_top_songs, stats.songs.map { "${it.artist} – ${it.title}" }),
        section(R.string.stats_top_artists, stats.artists.map { it.artist }),
        resources.getString(R.string.stats_share_footer),
    ).joinToString("\n\n")
}
