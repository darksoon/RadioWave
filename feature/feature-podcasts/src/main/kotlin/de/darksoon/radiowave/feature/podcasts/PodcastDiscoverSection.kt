// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.darksoon.radiowave.core.podcast.discover.ChartPodcast
import de.darksoon.radiowave.core.podcast.discover.FollowedShows
import de.darksoon.radiowave.core.podcast.discover.PodcastGenre
import de.darksoon.radiowave.core.podcast.discover.PodrollPreview
import de.darksoon.radiowave.core.ui.theme.CardBodyStyle
import de.darksoon.radiowave.core.ui.theme.CardCaptionStyle
import de.darksoon.radiowave.core.ui.theme.SectionTitleStyle

private val CardWidth = 128.dp
private val CardTextInset = 4.dp
private val RowPadding = PaddingValues(horizontal = 16.dp)

/**
 * "Suggested for you" and "Discover" (charts with genre chips) as items of the library list.
 * Rows run edge to edge like the radio home screen; text is inset by 16 dp.
 */
internal fun LazyListScope.discoverItems(
    state: DiscoverUiState,
    followed: FollowedShows,
    hasPodcasts: Boolean,
    onSelectGenre: (PodcastGenre?) -> Unit,
    onRetry: () -> Unit,
    onOpenChart: (ChartPodcast) -> Unit,
    onOpenPodroll: (PodrollPreview) -> Unit,
    onSuggestionsVisible: () -> Unit,
) {
    if (hasPodcasts && state.suggestionsEnabled) {
        item(key = "suggest_title") {
            // Composed only when scrolled near: suggestions are loaded from then on.
            LaunchedEffect(Unit) { onSuggestionsVisible() }
            DiscoverSectionTitle(stringResource(R.string.podcasts_suggest_title))
        }
        state.podrollSuggestions.forEachIndexed { index, suggestion ->
            // Titles of two followed shows may be equal: the index keeps keys unique.
            item(key = "podroll_$index") {
                Column {
                    DiscoverRowTitle(stringResource(R.string.podcasts_suggest_because, suggestion.sourceTitle))
                    LazyRow(contentPadding = RowPadding, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(suggestion.items, key = { it.feedUrl }) { preview ->
                            DiscoverCard(
                                title = preview.title,
                                subtitle = preview.author,
                                artworkUrl = preview.artworkUrl,
                                isFollowed = false,
                                onClick = { onOpenPodroll(preview) },
                            )
                        }
                    }
                }
            }
        }
        state.genreSuggestions.forEach { suggestion ->
            item(key = "genre_${suggestion.genre.name}") {
                Column {
                    DiscoverRowTitle(stringResource(R.string.podcasts_suggest_genre, stringResource(genreLabel(suggestion.genre))))
                    ChartRow(items = suggestion.items, followed = followed, onOpen = onOpenChart)
                }
            }
        }
        if (state.suggestionsLoading) {
            item(key = "suggest_loading") { LoadingRow(stringResource(R.string.podcasts_suggest_loading), height = 64.dp) }
        } else if (state.podrollSuggestions.isEmpty() && state.genreSuggestions.isEmpty()) {
            item(key = "suggest_empty") { DiscoverNote(stringResource(R.string.podcasts_suggest_empty)) }
        }
        item(key = "suggest_note") { DiscoverNote(stringResource(R.string.podcasts_suggest_note)) }
    }

    item(key = "discover_title") { DiscoverSectionTitle(stringResource(R.string.podcasts_discover_title)) }
    item(key = "discover_chips") {
        GenreChips(selected = state.chart.genre, onSelect = onSelectGenre)
    }
    val chart = state.chart
    item(key = "discover_chart") {
        when {
            chart.items.isNotEmpty() -> ChartRow(items = chart.items, followed = followed, onOpen = onOpenChart)
            chart.isLoading -> LoadingRow(stringResource(R.string.podcasts_discover_loading), height = CardWidth + 56.dp)
            else -> Column(modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                Text(
                    text = stringResource(if (chart.failed) R.string.podcasts_discover_error else R.string.podcasts_discover_empty),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (chart.failed) {
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.podcasts_discover_retry)) }
                }
            }
        }
    }
    item(key = "discover_note") {
        val fetchedAt = chart.fetchedAtMs
        val note = stringResource(R.string.podcasts_discover_note, chart.countryName)
        DiscoverNote(
            if (chart.isStale && fetchedAt != null) {
                stringResource(R.string.podcasts_discover_stale, formatDate(fetchedAt)) + " " + note
            } else {
                note
            },
        )
    }
}

@Composable
private fun LoadingRow(description: String, height: androidx.compose.ui.unit.Dp) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { CircularProgressIndicator(modifier = Modifier.size(28.dp)) }
}

@Composable
internal fun DiscoverSectionTitle(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, top = 18.dp, bottom = 4.dp)
            .semantics { heading() },
        style = SectionTitleStyle,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun DiscoverRowTitle(title: String) {
    Text(
        text = title,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 8.dp)
            .semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun DiscoverNote(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 4.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun GenreChips(selected: PodcastGenre?, onSelect: (PodcastGenre?) -> Unit) {
    LazyRow(
        contentPadding = RowPadding,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.padding(bottom = 8.dp),
    ) {
        item(key = "top") {
            FilterChip(
                selected = selected == null,
                onClick = { onSelect(null) },
                label = { Text(stringResource(R.string.podcasts_discover_top)) },
            )
        }
        items(PodcastGenre.entries, key = { it.name }) { genre ->
            FilterChip(
                selected = selected == genre,
                onClick = { onSelect(genre) },
                label = { Text(stringResource(genreLabel(genre))) },
            )
        }
    }
}

@Composable
private fun ChartRow(
    items: List<ChartPodcast>,
    followed: FollowedShows,
    onOpen: (ChartPodcast) -> Unit,
) {
    LazyRow(contentPadding = RowPadding, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(items, key = { it.collectionId }) { item ->
            DiscoverCard(
                title = item.title,
                subtitle = item.author,
                artworkUrl = item.artworkUrl,
                isFollowed = followed.podcastIdOf(item) != null,
                onClick = { onOpen(item) },
            )
        }
    }
}

@Composable
internal fun DiscoverCard(
    title: String,
    subtitle: String?,
    artworkUrl: String?,
    isFollowed: Boolean,
    onClick: () -> Unit,
) {
    val following = stringResource(R.string.podcasts_subscribed)
    val clickLabel = stringResource(if (isFollowed) R.string.podcasts_open_podcast else R.string.podcasts_open_preview)
    Column(
        modifier = Modifier
            .width(CardWidth)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClickLabel = clickLabel, onClick = onClick)
            .semantics(mergeDescendants = true) {
                if (isFollowed) stateDescription = following
            }
            // With CardTextInset: the round corner must not cut into the last line of text.
            .padding(bottom = 8.dp),
    ) {
        Box {
            PodcastArtwork(url = artworkUrl, contentDescription = null, size = CardWidth, cornerRadius = 16.dp)
            if (isFollowed) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = title,
            style = CardBodyStyle,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            minLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = CardTextInset),
        )
        Text(
            text = subtitle.orEmpty(),
            style = CardCaptionStyle,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = CardTextInset),
        )
    }
}

@StringRes
internal fun genreLabel(genre: PodcastGenre): Int = when (genre) {
    PodcastGenre.NEWS -> R.string.podcasts_genre_news
    PodcastGenre.COMEDY -> R.string.podcasts_genre_comedy
    PodcastGenre.SOCIETY_CULTURE -> R.string.podcasts_genre_society_culture
    PodcastGenre.SCIENCE -> R.string.podcasts_genre_science
    PodcastGenre.SPORTS -> R.string.podcasts_genre_sports
    PodcastGenre.TRUE_CRIME -> R.string.podcasts_genre_true_crime
    PodcastGenre.HISTORY -> R.string.podcasts_genre_history
    PodcastGenre.EDUCATION -> R.string.podcasts_genre_education
    PodcastGenre.KIDS_FAMILY -> R.string.podcasts_genre_kids_family
    PodcastGenre.BUSINESS -> R.string.podcasts_genre_business
    PodcastGenre.TECHNOLOGY -> R.string.podcasts_genre_technology
    PodcastGenre.MUSIC -> R.string.podcasts_genre_music
    PodcastGenre.HEALTH_FITNESS -> R.string.podcasts_genre_health_fitness
    PodcastGenre.ARTS -> R.string.podcasts_genre_arts
    PodcastGenre.FICTION -> R.string.podcasts_genre_fiction
    PodcastGenre.TV_FILM -> R.string.podcasts_genre_tv_film
    PodcastGenre.LEISURE -> R.string.podcasts_genre_leisure
    PodcastGenre.RELIGION_SPIRITUALITY -> R.string.podcasts_genre_religion
    PodcastGenre.GOVERNMENT -> R.string.podcasts_genre_government
}
