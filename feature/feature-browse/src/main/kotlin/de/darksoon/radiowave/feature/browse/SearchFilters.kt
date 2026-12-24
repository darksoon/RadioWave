// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Piano
import androidx.compose.material.icons.filled.Spa
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.util.Locale

internal class Genre(@param:StringRes val labelRes: Int, val tag: String, val icon: ImageVector? = null)

/** The first ones, which have an icon, are the tiles of the start page. */
internal val genres = listOf(
    Genre(R.string.browse_genre_techno, "techno", Icons.Filled.Headphones),
    Genre(R.string.browse_genre_rock, "rock", Icons.Filled.MusicNote),
    Genre(R.string.browse_genre_jazz, "jazz", Icons.Filled.Piano),
    Genre(R.string.browse_genre_chillout, "chill", Icons.Filled.Spa),
    Genre(R.string.browse_genre_pop, "pop", Icons.Filled.GraphicEq),
    Genre(R.string.browse_genre_classical, "classical", Icons.Filled.LibraryMusic),
    Genre(R.string.browse_genre_80s, "80s"),
    Genre(R.string.browse_genre_country, "country"),
    Genre(R.string.browse_genre_dance, "dance"),
    Genre(R.string.browse_genre_hardstyle, "hardstyle"),
    Genre(R.string.browse_genre_hip_hop, "hip hop"),
    Genre(R.string.browse_genre_house, "house"),
    Genre(R.string.browse_genre_metal, "metal"),
    Genre(R.string.browse_genre_news, "news"),
    Genre(R.string.browse_genre_schlager, "schlager"),
    Genre(R.string.browse_genre_trance, "trance"),
)

private val countryCodes = listOf(
    "DE", "AT", "CH", "US", "GB", "FR", "IT", "ES", "NL", "BE", "LU", "PL", "CZ", "DK", "SE", "NO", "FI", "HU",
    "RO", "GR", "TR", "PT", "IE", "HR", "UA", "CA", "MX", "BR", "AR", "AU", "NZ", "IN", "JP", "KR",
)

/** The offered countries, the user's own first. */
@Composable
internal fun rememberCountryCodes(): List<String> {
    val own = currentLocale().country.takeIf { it.length == 2 }
    return remember(own) { (listOfNotNull(own) + countryCodes).distinct() }
}

@Composable
private fun currentLocale(): Locale = LocalConfiguration.current.locales[0]

/** Country name in the app language; [fallback] (the directory's English name) for unknown codes. */
@Composable
internal fun countryName(code: String?, fallback: String? = null): String {
    val locale = currentLocale()
    return remember(code, fallback, locale) {
        val region = code?.trim()?.takeIf { it.length == 2 && it.all { char -> char in 'A'..'Z' || char in 'a'..'z' } }
        val name = region?.let { Locale.Builder().setRegion(it).build().getDisplayCountry(locale) }
        name?.takeIf { it.isNotBlank() && !it.equals(region, ignoreCase = true) } ?: fallback?.trim() ?: region.orEmpty()
    }
}

@Composable
internal fun genreName(tag: String): String =
    genres.firstOrNull { it.tag == tag }?.let { stringResource(it.labelRes) }
        ?: tag.replaceFirstChar { it.titlecase(Locale.ROOT) }

internal fun flagEmoji(countryCode: String): String =
    countryCode.uppercase(Locale.ROOT)
        .map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }
        .joinToString("")

/** Always visible below the search field, so setting a filter never moves anything. */
@Composable
internal fun FilterRow(
    selectedCountry: String?,
    selectedGenre: String?,
    sortOption: SortOption,
    actions: BrowseActions,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val countries = rememberCountryCodes()
        MenuChip(
            label = stringResource(R.string.browse_filter_country),
            selectedLabel = selectedCountry?.let { countryName(it) },
            options = countries,
            optionLabel = { "${flagEmoji(it)}  ${countryName(it)}" },
            onSelect = actions.onCountrySelected,
        )
        MenuChip(
            label = stringResource(R.string.browse_filter_genre),
            selectedLabel = selectedGenre?.let { genreName(it) },
            options = genres.map { it.tag },
            optionLabel = { genreName(it) },
            onSelect = actions.onGenreSelected,
        )
        MenuChip(
            label = stringResource(R.string.browse_filter_sort),
            selectedLabel = sortOption.takeIf { it != SortOption.POPULARITY }?.let { sortLabel(it) },
            options = SortOption.entries,
            optionLabel = { sortLabel(it) },
            onSelect = { actions.onSortOptionSelected(it ?: SortOption.POPULARITY) },
        )
    }
}

@Composable
private fun sortLabel(option: SortOption): String = stringResource(
    when (option) {
        SortOption.POPULARITY -> R.string.browse_sort_popularity
        SortOption.NAME -> R.string.browse_sort_name
        SortOption.COUNTRY -> R.string.browse_sort_country
    },
)

/** Opens a menu; once something is set, a tap removes it again ([onSelect] with null). */
@Composable
private fun <T> MenuChip(
    label: String,
    selectedLabel: String?,
    options: List<T>,
    optionLabel: @Composable (T) -> String,
    onSelect: (T?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = selectedLabel != null,
            onClick = { if (selectedLabel != null) onSelect(null) else expanded = true },
            label = { Text(selectedLabel ?: label) },
            trailingIcon = {
                Icon(
                    imageVector = if (selectedLabel != null) Icons.Filled.Close else Icons.Filled.ArrowDropDown,
                    contentDescription = selectedLabel?.let { stringResource(R.string.browse_cd_remove_filter, label) },
                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                )
            },
            colors = FilterChipDefaults.filterChipColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                labelColor = MaterialTheme.colorScheme.onSurface,
                iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                selectedContainerColor = MaterialTheme.colorScheme.primary,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                selectedTrailingIconColor = MaterialTheme.colorScheme.onPrimary,
            ),
            border = null,
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(optionLabel(option)) },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}
