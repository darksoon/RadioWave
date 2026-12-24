// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.darksoon.radiowave.core.data.locale.WeekStart
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.podcast.model.EpisodeTeaser
import de.darksoon.radiowave.core.podcast.playback.PodcastPlaybackError
import de.darksoon.radiowave.core.ui.components.StationLogoImage
import de.darksoon.radiowave.core.ui.components.StationNameText
import de.darksoon.radiowave.core.ui.theme.CardBodyStyle
import de.darksoon.radiowave.core.ui.theme.CardCaptionStyle
import java.time.format.TextStyle
import java.util.Date

/** Space left and right of every section. */
internal val HomeSidePadding = 20.dp

private val TileSpacing = 10.dp
private val FrequentTileMinWidth = 148.dp
private const val FREQUENT_ROWS = 2
private const val FREQUENT_MAX_COLUMNS = 4

/** From here on text needs the room more than pictures do. */
internal const val LARGE_TEXT = 1.3f

/** How much larger than normal the user reads (1 = normal), for sizes that must hold text. */
@Composable
internal fun textScale(): Float = with(LocalDensity.current) { 16.sp.toDp() / 16.dp }.coerceAtLeast(1f)

/** First start: nothing heard and nothing saved yet. */
@Composable
internal fun WelcomeCard(onSearch: () -> Unit, onOpenPodcasts: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HomeSidePadding, vertical = 6.dp),
        shape = RoundedCornerShape(24.dp),
        color = colors.primaryContainer,
        contentColor = colors.onPrimaryContainer,
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            WelcomeArt(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp),
            )
            Text(
                text = stringResource(R.string.home_welcome_title),
                modifier = Modifier
                    .padding(top = 16.dp)
                    .semantics { heading() },
                style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                text = stringResource(R.string.home_welcome_text),
                modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
                style = MaterialTheme.typography.bodyLarge,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Button(onClick = onSearch) { Text(stringResource(R.string.home_welcome_search)) }
                TextButton(onClick = onOpenPodcasts) { Text(stringResource(R.string.home_welcome_podcasts)) }
            }
        }
    }
}

/** The next alarm or reminder; opens its settings page. */
@Composable
internal fun UpcomingCard(upcoming: HomeUpcoming, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val isAlarm = upcoming.kind == HomeUpcoming.Kind.ALARM
    val time = upcomingTimeText(upcoming)
    Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceVariant,
        contentColor = colors.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(colors.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isAlarm) Icons.Filled.Alarm else Icons.Filled.Notifications,
                    contentDescription = null,
                    tint = colors.onPrimaryContainer,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(if (isAlarm) R.string.home_upcoming_alarm else R.string.home_upcoming_reminder),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.primary,
                )
                val title = upcoming.title
                Text(
                    text = if (title == null) time else stringResource(R.string.home_upcoming_titled, time, title),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (upcoming.isBlocked) {
                    Text(
                        text = stringResource(if (isAlarm) R.string.home_alarm_blocked else R.string.home_reminder_blocked),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                    )
                } else {
                    upcoming.stationName?.let { SupportingText(it) }
                }
            }
        }
    }
}

/** "Today, 20:00", "Tomorrow, 7:00 AM" or weekday and date. */
@Composable
private fun upcomingTimeText(upcoming: HomeUpcoming): String {
    val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val locale = LocalConfiguration.current.locales[0]
    fun format(skeleton: String): String =
        DateFormat.format(DateFormat.getBestDateTimePattern(locale, skeleton), Date(upcoming.atMs)).toString()

    val time = if (is24Hour) "HHmm" else "hmma"
    return when (upcoming.day) {
        HomeUpcoming.Day.TODAY -> stringResource(R.string.home_upcoming_today, format(time))
        HomeUpcoming.Day.TOMORROW -> stringResource(R.string.home_upcoming_tomorrow, format(time))
        HomeUpcoming.Day.LATER -> format("EEEdMMM$time")
    }
}

/** Compact tiles, two rows: more columns on wide windows, one column with very large text. */
@Composable
internal fun FrequentGrid(
    stations: List<Station>,
    currentStationUuid: String?,
    contentWidth: Dp,
    onStationClick: (Station) -> Unit,
) {
    val tileWidth = FrequentTileMinWidth * textScale()
    val columns = ((contentWidth - HomeSidePadding * 2 + TileSpacing) / (tileWidth + TileSpacing))
        .toInt()
        .coerceIn(1, FREQUENT_MAX_COLUMNS)
    TileGrid(items = stations.take(maxOf(columns, 2) * FREQUENT_ROWS), columns = columns) { station, modifier ->
        FrequentTile(
            station = station,
            isActive = station.uuid == currentStationUuid,
            onClick = { onStationClick(station) },
            modifier = modifier,
        )
    }
}

/** Equally wide cells; the last row keeps the width when it is not full. */
@Composable
internal fun <T> TileGrid(
    items: List<T>,
    columns: Int,
    modifier: Modifier = Modifier,
    cell: @Composable (T, Modifier) -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = HomeSidePadding),
        verticalArrangement = Arrangement.spacedBy(TileSpacing),
    ) {
        items.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(TileSpacing)) {
                row.forEach { item -> cell(item, Modifier.weight(1f)) }
                repeat(columns - row.size) { Spacer(modifier = Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun FrequentTile(
    station: Station,
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val nowPlaying = stringResource(R.string.home_favorite_now_playing)
    Surface(
        onClick = onClick,
        modifier = modifier.semantics { if (isActive) stateDescription = nowPlaying },
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceVariant,
        contentColor = colors.onSurface,
        border = if (isActive) BorderStroke(2.dp, colors.primary) else null,
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 64.dp)
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StationArtwork(
                imageUrl = station.faviconUrl,
                homepageUrl = station.homepageUrl,
                stationName = station.name,
                shape = RoundedCornerShape(10.dp),
                // This list is extra on Home: it must not cost extra requests at the start.
                fromCacheOnly = true,
                modifier = Modifier.size(48.dp),
            )
            StationNameText(
                name = station.name,
                style = CardBodyStyle,
                color = colors.onSurface,
                maxLines = 2,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 10.dp),
            )
            if (isActive) NowPlayingIcon()
        }
    }
}

@Composable
private fun NowPlayingIcon(modifier: Modifier = Modifier) {
    Icon(
        imageVector = Icons.Filled.GraphicEq,
        contentDescription = null, // the tile's state says it
        tint = MaterialTheme.colorScheme.primary,
        modifier = modifier.size(20.dp),
    )
}

/** Favorites as round logos in one row that scrolls sideways. */
@Composable
internal fun FavoriteRow(
    stations: List<Station>,
    currentStationUuid: String?,
    onStationClick: (Station) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = HomeSidePadding - 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(stations, key = { it.uuid }, contentType = { "favorite" }) { station ->
            FavoriteCircle(
                station = station,
                isActive = station.uuid == currentStationUuid,
                onClick = { onStationClick(station) },
            )
        }
    }
}

@Composable
private fun FavoriteCircle(station: Station, isActive: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val nowPlaying = stringResource(R.string.home_favorite_now_playing)
    Column(
        modifier = Modifier
            .width(84.dp * textScale().coerceAtMost(1.6f))
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { if (isActive) stateDescription = nowPlaying }
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.BottomEnd) {
            StationArtwork(
                imageUrl = station.faviconUrl,
                homepageUrl = station.homepageUrl,
                stationName = station.name,
                shape = CircleShape,
                modifier = Modifier
                    .size(72.dp)
                    .border(
                        width = if (isActive) 2.dp else 1.dp,
                        color = if (isActive) colors.primary else colors.outlineVariant,
                        shape = CircleShape,
                    ),
            )
            if (isActive) {
                NowPlayingIcon(
                    modifier = Modifier
                        .background(colors.surface, CircleShape)
                        .padding(3.dp),
                )
            }
        }
        StationNameText(
            name = station.name,
            style = CardBodyStyle.copy(fontSize = 12.sp, lineHeight = 15.sp),
            color = colors.onSurface,
            maxLines = 2,
            minLines = 2,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
        )
    }
}

/** What a section is for, as long as it has nothing to show. */
@Composable
internal fun SectionHint(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(horizontal = HomeSidePadding, vertical = 4.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The text opens the podcast, the button plays the episode right here. */
@Composable
internal fun EpisodeRow(
    episode: EpisodeTeaser,
    playback: HomePodcastPlayback,
    onOpen: () -> Unit,
    onTogglePlay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val isCurrent = playback.episodeId == episode.id
    val isActive = isCurrent && playback.isActive
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceVariant,
        contentColor = colors.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClickLabel = stringResource(R.string.home_episode_open), onClick = onOpen)
                    .padding(start = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (textScale() < LARGE_TEXT) PodcastCover(episode.artworkUrl)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 12.dp),
                ) {
                    Text(
                        text = episode.title,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    SupportingText(episode.podcastTitle)
                    EpisodeStatusLine(episode, playback.error.takeIf { isCurrent })
                }
            }
            FilledTonalIconButton(
                onClick = onTogglePlay,
                modifier = Modifier.size(48.dp),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                ),
            ) {
                Icon(
                    imageVector = if (isActive) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(
                        if (isActive) R.string.home_episode_pause else R.string.home_episode_play,
                        episode.title,
                    ),
                )
            }
        }
    }
}

@Composable
private fun EpisodeStatusLine(episode: EpisodeTeaser, error: PodcastPlaybackError?) {
    val colors = MaterialTheme.colorScheme
    if (error != null) {
        Text(
            text = stringResource(
                if (error == PodcastPlaybackError.MOBILE_DATA_BLOCKED) {
                    R.string.home_episode_error_mobile_data
                } else {
                    R.string.home_episode_error
                },
            ),
            style = CardCaptionStyle,
            color = colors.error,
        )
        return
    }
    val duration = episode.durationMs?.takeIf { it > 0L }
    if (episode.positionMs > 0L) {
        if (duration == null) return
        Text(
            text = stringResource(R.string.home_episode_remaining, durationText(episode.remainingMs ?: 0L)),
            style = CardCaptionStyle,
            color = colors.primary,
        )
        LinearProgressIndicator(
            progress = { (episode.positionMs.toFloat() / duration).coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
                .height(4.dp)
                .clearAndSetSemantics {}, // the text above says it
            trackColor = colors.outlineVariant,
            drawStopIndicator = {},
        )
    } else {
        val new = stringResource(R.string.home_episode_new)
        Text(
            text = if (duration == null) new else "$new · ${durationText(duration)}",
            style = CardCaptionStyle,
            color = colors.primary,
        )
    }
}

@Composable
private fun PodcastCover(url: String?) {
    val placeholder: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.Podcasts,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
    StationLogoImage(
        imageUrl = url,
        contentDescription = null,
        fromCacheOnly = true,
        loading = placeholder,
        error = placeholder,
        modifier = Modifier
            .size(56.dp)
            .clip(RoundedCornerShape(10.dp)),
    )
}

/** Only with the listening statistics turned on; opens them. */
@Composable
internal fun WeekCard(week: HomeWeek, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0]
    val context = LocalContext.current
    val days = remember(context, locale) { WeekStart.weekDays(context, locale) }
    val dayStyle = if (textScale() < LARGE_TEXT) TextStyle.SHORT_STANDALONE else TextStyle.NARROW_STANDALONE
    val highest = (week.weekdayMs.values.maxOrNull() ?: 0L).coerceAtLeast(1L)
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = HomeSidePadding, end = HomeSidePadding, top = 20.dp, bottom = 10.dp),
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceVariant,
        contentColor = colors.onSurface,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.home_week, durationText(week.totalMs)),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                Icon(imageVector = Icons.Filled.ChevronRight, contentDescription = null)
            }
            // The statistics page has the numbers per day, also for screen readers.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .clearAndSetSemantics {},
            ) {
                days.forEach { day ->
                    WeekBar(
                        share = (week.weekdayMs[day] ?: 0L).toFloat() / highest,
                        label = day.getDisplayName(dayStyle, locale),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun WeekBar(share: Float, label: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(modifier = Modifier.height(56.dp), contentAlignment = Alignment.BottomCenter) {
            Box(
                modifier = Modifier
                    .width(24.dp)
                    .fillMaxHeight(share.coerceIn(0.04f, 1f))
                    .background(
                        color = if (share > 0f) colors.primary else colors.outlineVariant,
                        shape = RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp),
                    ),
            )
        }
        Text(
            text = label,
            modifier = Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun SupportingText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** "6 h 20 min" or "45 min"; anything shorter counts as one minute. */
@Composable
private fun durationText(durationMs: Long): String {
    val minutes = (durationMs / 60_000L).coerceAtLeast(1L)
    return if (minutes >= 60) {
        stringResource(R.string.home_duration_hours, minutes / 60, minutes % 60)
    } else {
        stringResource(R.string.home_duration_minutes, minutes)
    }
}
