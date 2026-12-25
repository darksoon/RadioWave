// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.stats

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.darksoon.radiowave.core.model.ListeningPeriod
import de.darksoon.radiowave.core.model.ListeningStats
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.time.temporal.WeekFields

const val LISTENING_STATS_ROUTE = "listening_stats"

private val ContentMaxWidth = 640.dp
private val ChartHeight = 120.dp

/** Room for the floating mini player, as on Home. */
private val MiniPlayerClearance = 96.dp

/**
 * Listening statistics. Off until the user turns them on here; everything shown comes from
 * the local database and leaves the device only through the share button.
 */
@Composable
fun ListeningStatsScreen(
    onBack: () -> Unit,
    viewModel: ListeningStatsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val state = uiState
    val context = LocalContext.current
    val resources = LocalResources.current
    var confirmClear by rememberSaveable { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = MiniPlayerClearance),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item(key = "bar") {
            TopBar(
                onBack = onBack,
                onShare = if (state != null && state.stats.totalMs > 0) {
                    {
                        val send = Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, shareText(resources, state.period, state.stats))
                        context.startActivity(
                            Intent.createChooser(send, resources.getString(R.string.stats_share))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                } else {
                    null
                },
            )
        }
        when {
            state == null -> Unit
            !state.enabled && !state.hasData -> item(key = "intro") {
                Intro(onEnable = { viewModel.setEnabled(true) })
            }
            else -> {
                item(key = "switch") {
                    Section { EnabledRow(checked = state.enabled, onCheckedChange = viewModel::setEnabled) }
                }
                item(key = "periods") {
                    PeriodChips(selected = state.period, onSelect = viewModel::selectPeriod)
                }
                if (state.stats.totalMs > 0) {
                    statsItems(state.stats)
                } else {
                    item(key = "empty") {
                        Section {
                            Text(
                                text = stringResource(if (state.enabled) R.string.stats_empty else R.string.stats_empty_off),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }
                item(key = "footer") {
                    Section {
                        Text(
                            text = stringResource(R.string.stats_footer),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (state.hasData) {
                            OutlinedButton(
                                onClick = { confirmClear = true },
                                modifier = Modifier.padding(top = 12.dp),
                            ) { Text(stringResource(R.string.stats_clear)) }
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.stats_clear_title)) },
            text = { Text(stringResource(R.string.stats_clear_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clear()
                        confirmClear = false
                    },
                ) { Text(stringResource(R.string.stats_clear)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.stats_cancel)) }
            },
        )
    }
}

private fun LazyListScope.statsItems(stats: ListeningStats) {
    item(key = "total") { Section { Total(stats.totalMs) } }
    item(key = "weekdays") { Section { WeekdayChart(stats.weekdayMs) } }
    item(key = "stations") { Section { TopStations(stats.stations) } }
    if (stats.songs.isNotEmpty()) {
        item(key = "songs") {
            Section {
                TopPlays(
                    title = stringResource(R.string.stats_top_songs),
                    rows = stats.songs.map { PlaysRow(it.title, it.artist, it.plays) },
                )
            }
        }
        item(key = "artists") {
            Section {
                TopPlays(
                    title = stringResource(R.string.stats_top_artists),
                    rows = stats.artists.map { PlaysRow(it.artist, null, it.plays) },
                )
            }
        }
    }
}

@Composable
private fun TopBar(onBack: () -> Unit, onShare: (() -> Unit)?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.stats_back))
        }
        Text(
            text = stringResource(R.string.stats_title),
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        if (onShare != null) {
            IconButton(onClick = onShare) {
                Icon(Icons.Filled.Share, contentDescription = stringResource(R.string.stats_share))
            }
        }
    }
}

@Composable
private fun Section(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .widthIn(max = ContentMaxWidth)
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) { content() }
}

@Composable
private fun SectionHeading(text: String) {
    Text(
        text = text,
        modifier = Modifier
            .padding(bottom = 8.dp)
            .semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun Intro(onEnable: () -> Unit) {
    Section {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = Icons.Filled.BarChart,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(48.dp),
                )
                Text(
                    text = stringResource(R.string.stats_intro),
                    modifier = Modifier.padding(top = 16.dp),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(R.string.stats_local_only),
                    modifier = Modifier.padding(top = 8.dp, bottom = 20.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Button(onClick = onEnable) { Text(stringResource(R.string.stats_enable)) }
            }
        }
    }
}

@Composable
private fun EnabledRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(stringResource(R.string.stats_switch), style = MaterialTheme.typography.titleSmall)
            Text(
                text = stringResource(R.string.stats_local_only),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun PeriodChips(selected: ListeningPeriod, onSelect: (ListeningPeriod) -> Unit) {
    Row(
        modifier = Modifier
            .widthIn(max = ContentMaxWidth)
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ListeningPeriod.entries.forEach { period ->
            FilterChip(
                selected = period == selected,
                onClick = { onSelect(period) },
                label = { Text(stringResource(periodLabel(period))) },
            )
        }
    }
}

@Composable
private fun Total(totalMs: Long) {
    Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
        Text(
            text = durationText(LocalResources.current, totalMs),
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = stringResource(R.string.stats_listened),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** One bar per weekday from a common baseline; the line above names the tapped (else highest) day. */
@Composable
private fun WeekdayChart(weekdayMs: Map<DayOfWeek, Long>) {
    val resources = LocalResources.current
    val locale = LocalConfiguration.current.locales[0]
    val days = remember(locale) {
        val first = WeekFields.of(locale).firstDayOfWeek
        List(DayOfWeek.entries.size) { first.plus(it.toLong()) }
    }
    val highest = days.maxBy { weekdayMs[it] ?: 0L }
    val maxMs = (weekdayMs[highest] ?: 0L).coerceAtLeast(1L)
    var tapped by rememberSaveable { mutableStateOf<DayOfWeek?>(null) }
    val shown = tapped ?: highest

    fun describe(day: DayOfWeek) = resources.getString(
        R.string.stats_weekday_value,
        day.getDisplayName(TextStyle.FULL_STANDALONE, locale),
        durationText(resources, weekdayMs[day] ?: 0L),
    )

    SectionHeading(stringResource(R.string.stats_weekdays))
    Text(
        text = describe(shown),
        // The bars say the same to a screen reader.
        modifier = Modifier.clearAndSetSemantics {},
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        days.forEach { day ->
            val ms = weekdayMs[day] ?: 0L
            Column(
                modifier = Modifier
                    .weight(1f)
                    .selectable(selected = day == shown, role = Role.Button) { tapped = day }
                    .semantics(mergeDescendants = true) { contentDescription = describe(day) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(modifier = Modifier.height(ChartHeight), contentAlignment = Alignment.BottomCenter) {
                    if (ms > 0) {
                        Box(
                            modifier = Modifier
                                .width(20.dp)
                                .fillMaxHeight((ms.toFloat() / maxMs).coerceAtLeast(0.02f))
                                .background(
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = if (day == shown) 1f else 0.6f),
                                    shape = RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp),
                                ),
                        )
                    }
                }
                HorizontalDivider()
                Text(
                    text = day.getDisplayName(TextStyle.SHORT_STANDALONE, locale),
                    modifier = Modifier
                        .padding(vertical = 6.dp)
                        .clearAndSetSemantics {},
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun TopStations(stations: List<ListeningStats.StationTime>) {
    val resources = LocalResources.current
    val maxMs = stations.maxOfOrNull { it.listenedMs }?.coerceAtLeast(1L) ?: return
    SectionHeading(stringResource(R.string.stats_top_stations))
    stations.forEach { station ->
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .padding(vertical = 6.dp),
        ) {
            Row {
                Text(
                    text = station.name,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = durationText(resources, station.listenedMs),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box(
                modifier = Modifier
                    .padding(top = 4.dp)
                    .fillMaxWidth((station.listenedMs.toFloat() / maxMs).coerceAtLeast(0.02f))
                    .height(6.dp)
                    .background(
                        MaterialTheme.colorScheme.primary,
                        RoundedCornerShape(topEnd = 3.dp, bottomEnd = 3.dp),
                    ),
            )
        }
    }
}

private data class PlaysRow(val title: String, val subtitle: String?, val plays: Int)

@Composable
private fun TopPlays(title: String, rows: List<PlaysRow>) {
    SectionHeading(title)
    rows.forEachIndexed { index, row ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = (index + 1).toString(),
                modifier = Modifier.widthIn(min = 28.dp),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = row.title,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                row.subtitle?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = pluralStringResource(R.plurals.stats_plays, row.plays, row.plays),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
