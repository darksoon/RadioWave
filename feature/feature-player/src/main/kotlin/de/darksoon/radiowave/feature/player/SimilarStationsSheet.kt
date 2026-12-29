// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Radio
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.darksoon.radiowave.core.model.CountryNames
import de.darksoon.radiowave.core.model.SimilarStation
import de.darksoon.radiowave.core.model.SimilarStationsResult
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.ui.R as CoreUiR
import de.darksoon.radiowave.core.ui.components.StationLogoImage

/**
 * Player button "Similar stations": opens a bottom sheet with suggestions for the current
 * station. Nothing is looked up before the sheet is open.
 */
@Composable
internal fun SimilarStationsButton(
    station: Station,
    favoriteStationIds: Set<String>,
    onStationClick: (Station) -> Unit,
    onFavoriteClick: (Station) -> Unit,
    tint: Color,
    viewModel: PlayerViewModel,
) {
    var showSheet by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { showSheet = true }) {
        Icon(imageVector = Icons.Outlined.Radio, contentDescription = null, tint = tint)
        Spacer(modifier = Modifier.width(6.dp))
        Text(text = stringResource(R.string.player_similar_stations), color = tint)
    }
    if (showSheet) {
        SimilarStationsSheet(
            station = station,
            favoriteStationIds = favoriteStationIds,
            onStationClick = { picked ->
                showSheet = false
                onStationClick(picked)
            },
            onFavoriteClick = onFavoriteClick,
            onDismiss = { showSheet = false },
            viewModel = viewModel,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SimilarStationsSheet(
    station: Station,
    favoriteStationIds: Set<String>,
    onStationClick: (Station) -> Unit,
    onFavoriteClick: (Station) -> Unit,
    onDismiss: () -> Unit,
    viewModel: PlayerViewModel,
) {
    LaunchedEffect(station.uuid) { viewModel.loadSimilarStations(station) }
    val state by viewModel.similarStations.collectAsStateWithLifecycle()
    val result = state.result.takeIf { state.sourceStationUuid == station.uuid }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp),
        ) {
            Text(
                text = stringResource(R.string.player_similar_stations),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = similarReason(result) ?: station.name,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(8.dp))
            when (result) {
                null -> LoadingHint()
                is SimilarStationsResult.Found -> LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                    items(result.items, key = { it.station.uuid }) { item ->
                        SimilarStationRow(
                            item = item,
                            isFavorite = item.station.uuid in favoriteStationIds,
                            onClick = { onStationClick(item.station) },
                            onFavoriteClick = { onFavoriteClick(item.station) },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    }
                }
                SimilarStationsResult.NoMatch -> MessageHint(stringResource(R.string.player_similar_empty))
                SimilarStationsResult.NotEnoughInfo -> MessageHint(
                    stringResource(
                        if (station.isCustom || station.uuid.startsWith("custom-")) {
                            R.string.player_similar_no_info_own
                        } else {
                            R.string.player_similar_no_info
                        },
                    ),
                )
                SimilarStationsResult.Unavailable -> {
                    MessageHint(stringResource(R.string.player_similar_error))
                    OutlinedButton(
                        onClick = { viewModel.loadSimilarStations(station) },
                        modifier = Modifier.padding(bottom = 16.dp),
                    ) {
                        Text(stringResource(R.string.player_error_retry))
                    }
                }
            }
        }
    }
}

/** What the suggestions are based on, or null. */
@Composable
private fun similarReason(result: SimilarStationsResult?): String? {
    val found = result as? SimilarStationsResult.Found ?: return null
    val country = CountryNames.display(found.matchedCountryCode, found.matchedCountry, LocalConfiguration.current.locales[0])
    return when {
        found.matchedTags.isNotEmpty() -> stringResource(
            R.string.player_similar_based_on_tags,
            found.matchedTags.joinToString(", "),
        )
        country != null -> stringResource(R.string.player_similar_based_on_country, country)
        else -> null
    }
}

@Composable
private fun SimilarStationRow(
    item: SimilarStation,
    isFavorite: Boolean,
    onClick: () -> Unit,
    onFavoriteClick: () -> Unit,
) {
    val station = item.station
    val details = listOfNotNull(
        item.sharedTags.take(3).joinToString(", ").takeIf { it.isNotEmpty() },
        CountryNames.display(station.countryCode, station.country, LocalConfiguration.current.locales[0]),
    ).joinToString(" • ")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clickable(
                    onClickLabel = stringResource(CoreUiR.string.core_ui_play_station, station.name),
                    onClick = onClick,
                )
                .heightIn(min = 64.dp)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SimilarStationLogo(station)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = station.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (details.isNotEmpty()) {
                    Text(
                        text = details,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        IconButton(onClick = onFavoriteClick) {
            Icon(
                imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                contentDescription = stringResource(
                    if (isFavorite) R.string.player_similar_favorite_remove else R.string.player_similar_favorite_add,
                    station.name,
                ),
                tint = if (isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SimilarStationLogo(station: Station) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        // Initial underneath, so a missing or failed logo still leaves a readable tile.
        Text(
            text = station.name.firstOrNull()?.uppercase() ?: "?",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        StationLogoImage(
            imageUrl = station.faviconUrl,
            homepageUrl = station.homepageUrl,
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun LoadingHint() {
    val description = stringResource(R.string.player_similar_loading)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(modifier = Modifier.semantics { contentDescription = description })
    }
}

@Composable
private fun MessageHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(vertical = 16.dp),
    )
}
