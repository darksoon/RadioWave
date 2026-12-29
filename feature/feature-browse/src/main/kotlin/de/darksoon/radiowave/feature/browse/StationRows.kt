// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.ui.components.StationLogoImage
import de.darksoon.radiowave.core.ui.components.formatStreamQualityLabel
import de.darksoon.radiowave.core.ui.components.rememberCountryName

/** Compact line: logo, name with the matched part marked, country and quality, heart. */
@Composable
internal fun StationListRow(
    row: StationRow,
    isFavorite: Boolean,
    onClick: () -> Unit,
    onShowVariants: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val station = row.station
    val hasVariants = row.variants.size > 1
    val chooseQuality = stringResource(R.string.browse_cd_choose_quality, row.name)
    // Large fonts get a second line instead of cutting off everything.
    val maxLines = if (LocalDensity.current.fontScale > 1.3f) 2 else 1
    Column(modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = if (hasVariants) onShowVariants else null,
                    onLongClickLabel = if (hasVariants) chooseQuality else null,
                )
                .heightIn(min = 60.dp)
                .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                StationLogoImage(
                    imageUrl = station.faviconUrl,
                    homepageUrl = station.homepageUrl,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp),
            ) {
                Text(
                    text = highlightedName(row),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = maxLines,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (station.isInsecure()) InsecureIcon()
                    val details = listOfNotNull(
                        rememberCountryName(station.countryCode, station.country),
                        formatStreamQualityLabel(station.codec, station.bitrate),
                        if (hasVariants) {
                            pluralStringResource(R.plurals.browse_qualities, row.variants.size, row.variants.size)
                        } else {
                            null
                        },
                    )
                    Text(
                        text = details.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = maxLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (hasVariants) {
                IconButton(onClick = onShowVariants) {
                    Icon(
                        imageVector = Icons.Filled.ExpandMore,
                        contentDescription = chooseQuality,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            IconButton(onClick = onToggleFavorite) {
                Icon(
                    imageVector = if (isFavorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                    contentDescription = stringResource(
                        if (isFavorite) R.string.browse_cd_favorite_remove else R.string.browse_cd_favorite_add,
                        row.name,
                    ),
                    tint = if (isFavorite) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
        HorizontalDivider(
            modifier = Modifier.padding(start = 74.dp, end = 16.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
        )
    }
}

@Composable
private fun highlightedName(row: StationRow) = MaterialTheme.colorScheme.primary.let { color ->
    remember(row.name, row.highlights, color) {
        buildAnnotatedString {
            append(row.name)
            row.highlights.forEach { range ->
                addStyle(SpanStyle(color = color, fontWeight = FontWeight.ExtraBold), range.first, range.last + 1)
            }
        }
    }
}

@Composable
private fun InsecureIcon() {
    Icon(
        imageVector = Icons.Outlined.LockOpen,
        contentDescription = stringResource(R.string.browse_insecure),
        modifier = Modifier.size(14.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** All streams of a station; a tap plays that one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VariantsSheet(row: StationRow, onPlay: (Station) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(modifier = Modifier.navigationBarsPadding()) {
            item {
                Text(
                    text = row.name,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier
                        .padding(horizontal = 24.dp, vertical = 8.dp)
                        .semantics { heading() },
                )
            }
            items(row.variants, key = { it.uuid }) { station ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPlay(station) }
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = formatStreamQualityLabel(station.codec, station.bitrate)
                                ?: stringResource(R.string.browse_quality_unknown),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = station.name,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (station.isInsecure()) InsecureIcon()
                }
            }
        }
    }
}
