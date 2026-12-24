// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.data.repository.HomeLayout
import de.darksoon.radiowave.core.data.repository.homeLayout
import de.darksoon.radiowave.core.data.update.AvailableUpdate
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.duplicateKeyOrUuid
import de.darksoon.radiowave.core.ui.R as CoreUiR
import de.darksoon.radiowave.core.ui.components.HomeSkeletonLoader
import de.darksoon.radiowave.core.ui.components.StationLogoImage
import de.darksoon.radiowave.core.ui.components.StationNameText
import de.darksoon.radiowave.core.ui.components.rememberCountryName
import de.darksoon.radiowave.core.ui.theme.CardBodyStyle
import de.darksoon.radiowave.core.ui.theme.CardCaptionStyle
import de.darksoon.radiowave.core.ui.theme.GenreGradient
import de.darksoon.radiowave.core.ui.theme.SectionTitleStyle
import de.darksoon.radiowave.feature.home.R
import de.darksoon.radiowave.feature.savedtracks.SavedTracksButton

/** Everything [HomeContent] shows. */
internal data class HomeContentState(
    val ui: HomeUiState = HomeUiState(),
    val overview: HomeOverview = HomeOverview(),
    val genre: HomeGenreState = HomeGenreState(),
    val settings: AppSettingsState = AppSettingsState(),
    val similar: HomeSimilar = HomeSimilar(),
    val currentStation: Station? = null,
    val isPlaying: Boolean = false,
    val isConnecting: Boolean = false,
    /** Newer version of the app, or null. */
    val updateHint: AvailableUpdate? = null,
) {
    /** Playing or loaded now, else the last one heard. */
    val continueStation: Station? get() = currentStation ?: ui.recentStations.firstOrNull()

    /** Nothing heard, saved or followed yet. */
    val isFirstUse: Boolean
        get() = continueStation == null && ui.favoriteStations.isEmpty() && overview.episodes.isEmpty()
}

internal class HomeActions(
    val onStationClick: (Station) -> Unit = {},
    val onTogglePlayPause: () -> Unit = {},
    val onSearch: () -> Unit = {},
    val onViewAllFavorites: () -> Unit = {},
    val onOpenPodcasts: () -> Unit = {},
    val onOpenPodcast: (Long) -> Unit = {},
    val onToggleEpisode: (Long) -> Unit = {},
    val onOpenUpcoming: (HomeUpcoming.Kind) -> Unit = {},
    val onOpenListeningStats: () -> Unit = {},
    val onSelectGenre: (String) -> Unit = {},
    val onRetryGenre: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onSaveLayout: (HomeLayout) -> Unit = {},
    val onUpdate: () -> Unit = {},
    val onDismissUpdate: (AvailableUpdate) -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onStationClick: (Station) -> Unit,
    onViewAllFavorites: () -> Unit,
    onNavigateToBrowse: (String) -> Unit = {},
    onOpenPodcasts: () -> Unit = {},
    onOpenPodcast: (Long) -> Unit = {},
    // Settings page of the alarm or of the reminders.
    onOpenUpcoming: (HomeUpcoming.Kind) -> Unit = {},
    // Shell reicht den (ggf. Cast-) Player-Zustand und dessen Play/Pause durch;
    // null = eigener Zustand aus dem ViewModel.
    playerState: PlayerState? = null,
    onTogglePlayPause: (() -> Unit)? = null,
    onOpenListeningStats: () -> Unit = {},
    // Newer version of the app, or null.
    updateHint: AvailableUpdate? = null,
    onUpdate: () -> Unit = {},
    onDismissUpdate: (AvailableUpdate) -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: HomeViewModel = hiltViewModel(),
    overviewViewModel: HomeOverviewViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val overview by overviewViewModel.overview.collectAsStateWithLifecycle()
    val genreState by viewModel.genreState.collectAsStateWithLifecycle()
    val appSettings by viewModel.appSettings.collectAsStateWithLifecycle()
    val ownPlayerState by viewModel.playerState.collectAsStateWithLifecycle()
    val similarStations by viewModel.similarStations.collectAsStateWithLifecycle()
    val effectivePlayerState = playerState ?: ownPlayerState
    val currentStation = effectivePlayerState.currentStation

    // Only for the section that shows them; most station changes ask nobody (HomeSimilarController).
    LaunchedEffect(currentStation?.uuid, appSettings.homeShowDiscover) {
        if (currentStation != null && appSettings.homeShowDiscover) viewModel.loadSimilarStationsFor(currentStation)
    }

    // Only what is stored on the device is waited for, never the internet.
    if (!uiState.isLocalReady || !overview.isReady) {
        HomeSkeletonLoader(modifier = modifier)
        return
    }
    PullToRefreshBox(
        isRefreshing = uiState.isRefreshing,
        onRefresh = { viewModel.refresh() },
        modifier = modifier,
    ) {
        HomeContent(
            state = HomeContentState(
                ui = uiState,
                overview = overview,
                genre = genreState,
                settings = appSettings,
                similar = similarStations,
                currentStation = currentStation,
                isPlaying = effectivePlayerState.isPlaying,
                isConnecting = effectivePlayerState.isLoading || effectivePlayerState.isBuffering,
                updateHint = updateHint,
            ),
            actions = HomeActions(
                onStationClick = onStationClick,
                onTogglePlayPause = onTogglePlayPause ?: viewModel::togglePlayPause,
                onSearch = { onNavigateToBrowse("") },
                onViewAllFavorites = onViewAllFavorites,
                onOpenPodcasts = onOpenPodcasts,
                onOpenPodcast = onOpenPodcast,
                onToggleEpisode = overviewViewModel::toggleEpisode,
                onOpenUpcoming = onOpenUpcoming,
                onOpenListeningStats = onOpenListeningStats,
                onSelectGenre = viewModel::selectGenre,
                onRetryGenre = viewModel::retryGenre,
                onRetry = viewModel::refresh,
                onSaveLayout = viewModel::updateHome,
                onUpdate = onUpdate,
                onDismissUpdate = onDismissUpdate,
            ),
            savedTracksButton = { SavedTracksButton(iconOnly = true) },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

internal const val HOME_LIST_TAG = "home_list"

/** Two cards side by side and more columns from here on. */
private val WideFrom = 600.dp
private val MaxContentWidth = 1080.dp

/**
 * The own things first (continue, often played, favorites, what comes next, podcasts), then
 * what there is to discover. A section without content is left out.
 */
@Composable
internal fun HomeContent(
    state: HomeContentState,
    actions: HomeActions,
    modifier: Modifier = Modifier,
    savedTracksButton: @Composable () -> Unit = {},
) {
    var showCustomize by rememberSaveable { mutableStateOf(false) }
    val settings = state.settings

    // Variants of the same station (different stream URLs) collapse to one card.
    val recentStations = remember(state.ui.recentStations) { state.ui.recentStations.withoutVariants(12) }
    // Discover = top stations minus favourites (recent ones may appear again — v1.0.19
    // excluded recent too, the handy build only excludes favourites).
    val discoverStations = remember(state.ui.topStations, state.ui.favoriteStations) {
        val favoriteKeys = state.ui.favoriteStations.map { it.duplicateKeyOrUuid() }.toSet()
        state.ui.topStations.filterNot { it.duplicateKeyOrUuid() in favoriteKeys }.withoutVariants(12)
    }
    val currentUuid = state.currentStation?.uuid

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val contentWidth = minOf(maxWidth, MaxContentWidth)
        val isWide = maxWidth >= WideFrom
        val largeText = textScale() >= LARGE_TEXT

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .testTag(HOME_LIST_TAG),
            // Bottom: room for the mini player, which is taller in landscape.
            contentPadding = PaddingValues(
                start = (maxWidth - contentWidth) / 2,
                end = (maxWidth - contentWidth) / 2,
                top = 8.dp,
                bottom = 120.dp,
            ),
        ) {
            item(key = "brand") { HomeHeader(savedTracksButton) }

            item(key = "search") { HomeSearchCard(onClick = actions.onSearch) }

            val updateHint = state.updateHint
            if (updateHint != null) {
                item(key = "update") {
                    UpdateHint(
                        update = updateHint,
                        onUpdate = actions.onUpdate,
                        onDismiss = { actions.onDismissUpdate(updateHint) },
                    )
                }
            }

            if (state.isFirstUse) {
                item(key = "welcome") {
                    WelcomeCard(onOpenPodcasts = actions.onOpenPodcasts)
                }
            }

            val upcoming = state.overview.upcoming
            val continueStation = state.continueStation
            val upcomingBesideContinue = isWide && !largeText && upcoming != null && continueStation != null
            if (continueStation != null) {
                item(key = "continue") {
                    val isActive = currentUuid == continueStation.uuid
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                            .padding(horizontal = HomeSidePadding, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ContinueListeningCard(
                            station = continueStation,
                            isPlaying = state.isPlaying && isActive,
                            isConnecting = state.isConnecting && isActive,
                            onClick = {
                                if (isActive) actions.onTogglePlayPause() else actions.onStationClick(continueStation)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                        )
                        if (upcomingBesideContinue && upcoming != null) {
                            UpcomingCard(
                                upcoming = upcoming,
                                onClick = { actions.onOpenUpcoming(upcoming.kind) },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            )
                        }
                    }
                }
            }

            val frequentStations = state.overview.frequentStations
            // A single station is already in the card above.
            val showFrequent = settings.homeShowFrequent && frequentStations.size > 1
            if (showFrequent) {
                item(key = "frequent_title") { SectionTitle(title = stringResource(R.string.home_section_frequent)) }
                item(key = "frequent") {
                    FrequentGrid(
                        stations = frequentStations,
                        currentStationUuid = currentUuid,
                        contentWidth = contentWidth,
                        onStationClick = actions.onStationClick,
                    )
                }
            }

            if (state.ui.favoriteStations.isNotEmpty()) {
                item(key = "favorites_title") {
                    SectionTitle(
                        title = stringResource(R.string.home_section_favorites),
                        actionLabel = stringResource(R.string.home_section_all),
                        onActionClick = actions.onViewAllFavorites,
                    )
                }
                item(key = "favorites") {
                    FavoriteRow(
                        stations = state.ui.favoriteStations,
                        currentStationUuid = currentUuid,
                        onStationClick = actions.onStationClick,
                    )
                }
            } else if (!state.isFirstUse && !showFrequent) {
                // Only while the app is new: whoever listens without favorites isn't told again.
                item(key = "favorites_title") { SectionTitle(title = stringResource(R.string.home_section_favorites)) }
                item(key = "favorites") { SectionHint(stringResource(R.string.home_favorites_hint)) }
            }

            if (upcoming != null && !upcomingBesideContinue) {
                item(key = "upcoming") {
                    UpcomingCard(
                        upcoming = upcoming,
                        onClick = { actions.onOpenUpcoming(upcoming.kind) },
                        modifier = Modifier.padding(horizontal = HomeSidePadding, vertical = 10.dp),
                    )
                }
            }

            val episodes = state.overview.episodes
            if (settings.homeShowPodcasts && episodes.isNotEmpty()) {
                item(key = "podcasts_title") {
                    SectionTitle(
                        title = stringResource(R.string.home_section_podcasts),
                        actionLabel = stringResource(R.string.home_section_all),
                        onActionClick = actions.onOpenPodcasts,
                    )
                }
                item(key = "podcasts") {
                    TileGrid(items = episodes, columns = if (isWide && !largeText) 2 else 1) { episode, cellModifier ->
                        EpisodeRow(
                            episode = episode,
                            playback = state.overview.podcast,
                            onOpen = { actions.onOpenPodcast(episode.podcastId) },
                            onTogglePlay = { actions.onToggleEpisode(episode.id) },
                            modifier = cellModifier,
                        )
                    }
                }
            }

            if (settings.homeShowRecent && recentStations.isNotEmpty()) {
                item(key = "recent_title") {
                    SectionTitle(
                        title = stringResource(R.string.home_section_recent),
                        actionLabel = stringResource(R.string.home_listening_stats),
                        onActionClick = actions.onOpenListeningStats,
                    )
                }
                item(key = "recent") {
                    StationRow(stations = recentStations, onStationClick = actions.onStationClick)
                }
            }

            state.overview.week?.let { week ->
                item(key = "week") { WeekCard(week = week, onClick = actions.onOpenListeningStats) }
            }

            genreItems(state.genre, settings.homeGenres, actions)

            if (settings.homeShowDiscover) {
                // The list may stem from an earlier station and then contain the current one.
                val suggestions = state.similar.stations.filter { it.uuid != currentUuid }
                val source = state.similar.source.takeIf { currentUuid != null && suggestions.isNotEmpty() }
                val stations = if (source != null) suggestions else discoverStations
                if (stations.isNotEmpty()) {
                    item(key = "discover_title") {
                        SectionTitle(
                            title = when {
                                source == null -> stringResource(R.string.home_section_discover)
                                source.uuid == currentUuid ->
                                    stringResource(R.string.home_section_similar_because, source.name)
                                else -> stringResource(R.string.home_section_similar_because_earlier, source.name)
                            },
                        )
                    }
                    item(key = "discover") {
                        StationRow(stations = stations, onStationClick = actions.onStationClick)
                    }
                }
            }

            if (state.ui.hasError) {
                item(key = "load_error") {
                    Column(modifier = Modifier.padding(20.dp)) {
                        Text(
                            text = stringResource(R.string.home_error_load),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = actions.onRetry) {
                            Text(stringResource(R.string.home_genre_retry))
                        }
                    }
                }
            }

            item(key = "customize") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = HomeSidePadding, vertical = 20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    OutlinedButton(onClick = { showCustomize = true }) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.home_customize),
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }
        }
    }

    if (showCustomize) {
        CustomizeHomeDialog(
            layout = settings.homeLayout,
            onDismiss = { showCustomize = false },
            onSave = { layout ->
                actions.onSaveLayout(layout)
                showCustomize = false
            },
        )
    }
}

/** Genre tiles and the stations of the selected one. */
private fun LazyListScope.genreItems(
    genreState: HomeGenreState,
    genres: List<String>,
    actions: HomeActions,
) {
    item(key = "personalize") {
        SectionTitle(title = stringResource(R.string.home_your_genres))
    }

    item(key = "genres") {
        LazyRow(
            contentPadding = PaddingValues(horizontal = HomeSidePadding),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(genres, key = { genre -> genre }) { genre ->
                GenreTile(
                    genre = genre,
                    isSelected = genreState.selectedGenre == genre,
                    onClick = { actions.onSelectGenre(genre) },
                )
            }
        }
    }

    item(key = "genre_title") {
        SectionTitle(
            title = stringResource(R.string.home_genre_stations, genreState.selectedGenre.capitalizeGenre()),
        )
    }

    if (genreState.stations.isNotEmpty()) {
        item(key = "genre_stations") {
            StationRow(stations = genreState.stations, onStationClick = actions.onStationClick)
        }
    }

    if (genreState.isLoading && genreState.stations.isEmpty()) {
        item(key = "loading") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(80.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(28.dp))
            }
        }
    } else if (genreState.hasError || genreState.stations.isEmpty()) {
        item(key = "genre_error") {
            Column(modifier = Modifier.padding(horizontal = HomeSidePadding)) {
                Text(
                    text = stringResource(
                        if (genreState.hasError) R.string.home_genre_error else R.string.home_genre_empty,
                    ),
                )
                TextButton(onClick = actions.onRetryGenre) {
                    Text(stringResource(R.string.home_genre_retry))
                }
            }
        }
    }
}

/** Wordmark (light/dark variant) and the saved-songs shortcut. */
@Composable
private fun HomeHeader(savedTracksButton: @Composable () -> Unit) {
    val useLightWordmark = MaterialTheme.colorScheme.background.luminance() > 0.5f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // The pictures have different empty margins; both logos line up with the cards.
            .padding(start = if (useLightWordmark) 11.dp else 18.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(
                if (useLightWordmark) CoreUiR.drawable.radiowave_wordmark_light_v2 else CoreUiR.drawable.radiowave_wordmark_v2,
            ),
            contentDescription = "RadioWave",
            modifier = Modifier
                .weight(1f)
                .height(56.dp),
            alignment = Alignment.CenterStart,
            contentScale = ContentScale.Fit,
        )
        savedTracksButton()
    }
}

/**
 * Entry to the station/genre search. Home has no inline search field — the card opens
 * Browse with an empty query.
 */
@Composable
private fun HomeSearchCard(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(R.string.home_search_hint),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/**
 * "Continue listening" card: the playing station, or the most recent one when nothing plays.
 * Tapping the playing station toggles play/pause instead of restarting it.
 */
@Composable
private fun ContinueListeningCard(
    station: Station,
    isPlaying: Boolean,
    isConnecting: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val largeText = textScale() >= LARGE_TEXT
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = colors.primaryContainer,
            contentColor = colors.onPrimaryContainer,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StationArtwork(
                imageUrl = station.faviconUrl,
                homepageUrl = station.homepageUrl,
                stationName = station.name,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.size(if (largeText) 56.dp else 88.dp),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
            ) {
                Text(
                    text = stringResource(
                        when {
                            isConnecting -> R.string.home_continue_connecting
                            isPlaying -> R.string.home_continue_playing
                            else -> R.string.home_continue_listening
                        },
                    ),
                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(modifier = Modifier.height(2.dp))
                // Not StationNameText: it can't tell its height beside the reminder card.
                Text(
                    text = station.name,
                    style = MaterialTheme.typography.titleLarge.copy(hyphens = Hyphens.Auto),
                    maxLines = if (largeText) 3 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val details = listOfNotNull(
                    rememberCountryName(station.countryCode, station.country),
                    station.bitrate?.takeIf { it > 0 }?.let { "$it kbps" },
                ).joinToString(" · ")
                if (details.isNotBlank()) {
                    Text(
                        text = details,
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 2,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .background(colors.primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                val showPause = isPlaying || isConnecting
                Icon(
                    imageVector = if (showPause) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(
                        if (showPause) R.string.home_continue_pause else R.string.home_continue_play,
                    ),
                    modifier = Modifier.size(28.dp),
                    tint = colors.onPrimary,
                )
            }
        }
    }
}

@DrawableRes
private fun genreImage(genre: String): Int = when (genre) {
    "techno" -> CoreUiR.drawable.genre_techno_v1
    "jazz" -> CoreUiR.drawable.genre_jazz_v1
    "rock" -> CoreUiR.drawable.genre_rock_v1
    else -> CoreUiR.drawable.genre_chillout_v1
}

private fun String.capitalizeGenre(): String = replaceFirstChar { it.titlecase() }

@Composable
private fun GenreTile(
    genre: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier
            .width(148.dp * textScale().coerceAtMost(1.6f))
            .height(106.dp)
            .semantics { selected = isSelected },
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.dp,
            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        ),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Image(
                painter = painterResource(genreImage(genre)),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)),
                        ),
                    ),
            )
            Text(
                text = genre.capitalizeGenre(),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

/** Horizontal row of station cards (genre stations, recently played, discover/similar). */
@Composable
private fun StationRow(
    stations: List<Station>,
    onStationClick: (Station) -> Unit,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(stations, key = { station -> station.uuid }, contentType = { "station" }) { station ->
            RecentStationCard(
                station = station,
                onClick = { onStationClick(station) },
            )
        }
    }
}

@Composable
private fun CustomizeHomeDialog(
    layout: HomeLayout,
    onDismiss: () -> Unit,
    onSave: (HomeLayout) -> Unit,
) {
    // Dialog-local draft; nothing is written until "Save".
    var draft by remember { mutableStateOf(layout) }
    val selectedGenres = draft.genres

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { onSave(draft) }) {
                Text(stringResource(R.string.home_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.home_cancel))
            }
        },
        title = { Text(stringResource(R.string.home_customize)) },
        text = {
            LazyColumn {
                item {
                    Text(
                        text = stringResource(R.string.home_customize_help),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                // Selected genres in the user's order, then the unselected ones.
                val ordered = selectedGenres +
                    HomeGenreController.SUPPORTED_GENRES.filterNot { it in selectedGenres }
                items(ordered, key = { genre -> genre }) { genre ->
                    val isChecked = genre in selectedGenres
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = isChecked,
                            onCheckedChange = { checked ->
                                draft = draft.copy(
                                    genres = if (checked) selectedGenres + genre else selectedGenres - genre,
                                )
                            },
                            // At least one genre must stay selected.
                            enabled = !isChecked || selectedGenres.size > 1,
                        )
                        Text(
                            text = genre.capitalizeGenre(),
                            modifier = Modifier.weight(1f),
                        )
                        if (selectedGenres.indexOf(genre) > 0) {
                            IconButton(
                                onClick = {
                                    val reordered = selectedGenres.toMutableList()
                                    val index = reordered.indexOf(genre)
                                    java.util.Collections.swap(reordered, index, index - 1)
                                    draft = draft.copy(genres = reordered)
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ArrowUpward,
                                    contentDescription = stringResource(R.string.home_move_up, genre),
                                )
                            }
                        }
                    }
                }
                item {
                    CustomizeToggleRow(
                        label = stringResource(R.string.home_section_frequent),
                        checked = draft.showFrequent,
                        onCheckedChange = { draft = draft.copy(showFrequent = it) },
                    )
                }
                item {
                    CustomizeToggleRow(
                        label = stringResource(R.string.home_section_podcasts),
                        checked = draft.showPodcasts,
                        onCheckedChange = { draft = draft.copy(showPodcasts = it) },
                    )
                }
                item {
                    CustomizeToggleRow(
                        label = stringResource(R.string.home_section_recent),
                        checked = draft.showRecent,
                        onCheckedChange = { draft = draft.copy(showRecent = it) },
                    )
                }
                item {
                    CustomizeToggleRow(
                        label = stringResource(R.string.home_section_discover),
                        checked = draft.showDiscover,
                        onCheckedChange = { draft = draft.copy(showDiscover = it) },
                    )
                }
            }
        },
    )
}

@Composable
private fun CustomizeToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(
            text = label,
            modifier = Modifier
                .weight(1f)
                .padding(start = 8.dp),
        )
    }
}

/** Heading of a section; the button moves below it when both don't fit in one line. */
@Composable
private fun SectionTitle(
    title: String,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
) {
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = HomeSidePadding, end = HomeSidePadding, top = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            // As high as a line with a button, so all sections have the same distances.
            modifier = Modifier
                .heightIn(min = 48.dp)
                .wrapContentHeight()
                .padding(end = 8.dp)
                .semantics { heading() },
            style = SectionTitleStyle,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (actionLabel != null && onActionClick != null) {
            Surface(
                onClick = onActionClick,
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(12.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Icon(
                        imageVector = Icons.Default.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .padding(start = 2.dp)
                            .size(16.dp),
                    )
                }
            }
        }
    }
}

/** Large sizes grow less than small ones, and a line grows like its letters. */
@Composable
private fun TextStyle.shownLineHeight(): Dp =
    with(LocalDensity.current) { fontSize.toDp() * (lineHeight.value / fontSize.value) }

@Composable
private fun RecentStationCard(
    station: Station,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Fixed height, so all cards of a row are equal; it grows with the text.
    val textHeight = CardBodyStyle.shownLineHeight() * 2 + CardCaptionStyle.shownLineHeight()
    Card(
        onClick = onClick,
        modifier = modifier
            .width(94.dp * textScale().coerceAtMost(1.6f))
            .height(82.dp + textHeight),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
        ) {
            // der blur(16.dp) aus v1.0.19 ist entfallen, nur noch der Verlauf.
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.1f),
                                Color.Transparent,
                            ),
                            radius = 180f,
                        ),
                    ),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(50.dp)
                        .clip(CircleShape)
                        .border(
                            width = 1.5.dp,
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                            shape = CircleShape,
                        )
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center,
                ) {
                    StationArtwork(
                        imageUrl = station.faviconUrl,
                        homepageUrl = station.homepageUrl,
                        stationName = station.name,
                        shape = CircleShape,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(3.dp),
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                StationNameText(
                    name = station.name,
                    style = CardBodyStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
                rememberCountryName(station.countryCode, station.country)?.let { country ->
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = country,
                        style = CardCaptionStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** Station logo, or the first letter of the name. Says nothing itself: the name is beside it. */
@Composable
internal fun StationArtwork(
    imageUrl: String?,
    homepageUrl: String?,
    stationName: String,
    shape: Shape,
    modifier: Modifier = Modifier,
    fromCacheOnly: Boolean = false,
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface),
        contentAlignment = Alignment.Center,
    ) {
        if (imageUrl.isNullOrBlank() && homepageUrl.isNullOrBlank()) {
            ArtworkFallback(stationName)
        } else {
            StationLogoImage(
                imageUrl = imageUrl,
                homepageUrl = homepageUrl,
                contentDescription = null,
                fromCacheOnly = fromCacheOnly,
                modifier = Modifier.fillMaxSize(),
                loading = { ArtworkFallback(stationName) },
            )
        }
    }
}

@Composable
private fun ArtworkFallback(stationName: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.linearGradient(GenreGradient))
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stationName.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?",
            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
            color = Color.White,
        )
    }
}
