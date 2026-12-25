// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.ui.components.rememberCountryName
import kotlinx.coroutines.flow.first

internal const val SEARCH_FIELD_TAG = "search_field"
internal const val RESULT_LIST_TAG = "search_results"

/** Everything the search screen can do, so that its content needs no ViewModel. */
internal class BrowseActions(
    val onSearchTextChange: (TextFieldValue) -> Unit = {},
    val onClearSearchText: () -> Unit = {},
    val onSubmitSearch: () -> Unit = {},
    val onSearchFor: (String) -> Unit = {},
    val onRemoveRecent: (String) -> Unit = {},
    val onClearRecents: () -> Unit = {},
    val onCountrySelected: (String?) -> Unit = {},
    val onGenreSelected: (String?) -> Unit = {},
    val onSortOptionSelected: (SortOption) -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onPlay: (Station) -> Unit = {},
    val onPlayStream: (StationRow, Station) -> Unit = { _, _ -> },
    val onToggleFavorite: (StationRow) -> Unit = {},
)

internal data class BrowseContentState(
    val searchText: TextFieldValue = TextFieldValue(),
    val search: SearchState = SearchState(),
    val selectedCountry: String? = null,
    val selectedGenre: String? = null,
    val recentSearches: List<String> = emptyList(),
    val popular: SearchResults? = null,
    val isPopularRefreshing: Boolean = false,
    val favorites: FavoriteIndex = FavoriteIndex(),
    val directoryAvailable: Boolean = true,
    val stationMirrorEnabled: Boolean = false,
)

@Composable
fun BrowseScreen(
    modifier: Modifier = Modifier,
    viewModel: BrowseViewModel = hiltViewModel(),
) {
    val search by viewModel.searchState.collectAsStateWithLifecycle()
    val selectedCountry by viewModel.selectedCountry.collectAsStateWithLifecycle()
    val selectedGenre by viewModel.selectedGenre.collectAsStateWithLifecycle()
    val recentSearches by viewModel.recentSearches.collectAsStateWithLifecycle()
    val popular by viewModel.popular.collectAsStateWithLifecycle()
    val isPopularRefreshing by viewModel.popularRefreshing.collectAsStateWithLifecycle()
    val favorites by viewModel.favorites.collectAsStateWithLifecycle()
    val directoryAvailable by viewModel.directoryAvailable.collectAsStateWithLifecycle()
    val stationMirrorEnabled by viewModel.stationMirrorEnabled.collectAsStateWithLifecycle()

    val locale = LocalConfiguration.current.locales[0]
    LaunchedEffect(locale) { viewModel.onLocaleChanged(locale) }

    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val windowInfo = LocalWindowInfo.current
    val pendingRequest by BrowseRequests.pending.collectAsStateWithLifecycle()
    LaunchedEffect(pendingRequest) {
        val request = pendingRequest ?: return@LaunchedEffect
        when (request) {
            is BrowseRequests.Request.Genre -> viewModel.openGenre(request.tag)
            BrowseRequests.Request.Type -> {
                // On a cold start the keyboard only opens once the window has the focus.
                snapshotFlow { windowInfo.isWindowFocused }.first { it }
                focusRequester.requestFocus()
                keyboard?.show()
            }
        }
        BrowseRequests.consume(request)
    }

    val actions = remember(viewModel) {
        BrowseActions(
            onSearchTextChange = viewModel::onSearchTextChange,
            onClearSearchText = viewModel::clearSearchText,
            onSubmitSearch = viewModel::submitSearch,
            onSearchFor = viewModel::searchFor,
            onRemoveRecent = viewModel::removeRecentSearch,
            onClearRecents = viewModel::clearRecentSearches,
            onCountrySelected = viewModel::selectCountry,
            onGenreSelected = viewModel::selectGenre,
            onSortOptionSelected = viewModel::sortBy,
            onRefresh = viewModel::refresh,
            onPlay = viewModel::playStation,
            onPlayStream = viewModel::playStream,
            onToggleFavorite = viewModel::toggleFavorite,
        )
    }
    BrowseContent(
        state = BrowseContentState(
            searchText = viewModel.searchText,
            search = search,
            selectedCountry = selectedCountry,
            selectedGenre = selectedGenre,
            recentSearches = recentSearches,
            popular = popular,
            isPopularRefreshing = isPopularRefreshing,
            favorites = favorites,
            directoryAvailable = directoryAvailable,
            stationMirrorEnabled = stationMirrorEnabled,
        ),
        actions = actions,
        focusRequester = focusRequester,
        modifier = modifier,
    )
}

/**
 * The search field and the filters are fixed at the top in every state; only the list below
 * changes. Nothing above the list may appear or disappear, or typing makes the page jump.
 */
@Composable
internal fun BrowseContent(
    state: BrowseContentState,
    actions: BrowseActions,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester = remember { FocusRequester() },
) {
    val focusManager = LocalFocusManager.current
    var variantsOf by remember { mutableStateOf<StationRow?>(null) }
    val play = { station: Station ->
        focusManager.clearFocus()
        actions.onPlay(station)
    }

    Column(modifier = modifier.fillMaxSize()) {
        SearchHeader(state, actions, focusRequester)
        Box(modifier = Modifier.fillMaxWidth().height(LOADING_BAR_HEIGHT)) {
            if (state.search.isLoading && !state.search.isRefreshing) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxSize(),
                    trackColor = Color.Transparent,
                )
            }
        }
        val results = state.search.results
        if (results == null) {
            StartPage(state, actions, onPlay = play, onShowVariants = { variantsOf = it })
        } else {
            ResultList(state, results, actions, onPlay = play, onShowVariants = { variantsOf = it })
        }
    }

    variantsOf?.let { row ->
        VariantsSheet(
            row = row,
            onPlay = { station ->
                variantsOf = null
                focusManager.clearFocus()
                actions.onPlayStream(row, station)
            },
            onDismiss = { variantsOf = null },
        )
    }
}

@Composable
private fun SearchHeader(state: BrowseContentState, actions: BrowseActions, focusRequester: FocusRequester) {
    // Low windows (phone in landscape) have no room for two lines above the list.
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val sideBySide = LocalWindowInfo.current.containerDpSize.height < 480.dp && maxWidth >= 600.dp
        if (sideBySide) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SearchField(state.searchText, actions, focusRequester, Modifier.weight(1f).padding(start = 16.dp))
                FilterRow(
                    selectedCountry = state.selectedCountry,
                    selectedGenre = state.selectedGenre,
                    sortOption = state.search.sortOption,
                    actions = actions,
                    modifier = Modifier.weight(1f),
                )
            }
        } else {
            Column {
                SearchField(
                    text = state.searchText,
                    actions = actions,
                    focusRequester = focusRequester,
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )
                FilterRow(
                    selectedCountry = state.selectedCountry,
                    selectedGenre = state.selectedGenre,
                    sortOption = state.search.sortOption,
                    actions = actions,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun SearchField(
    text: TextFieldValue,
    actions: BrowseActions,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    TextField(
        value = text,
        onValueChange = actions.onSearchTextChange,
        modifier = modifier
            .focusRequester(focusRequester)
            .testTag(SEARCH_FIELD_TAG),
        placeholder = {
            Text(stringResource(R.string.browse_search_placeholder), maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = if (text.text.isEmpty()) {
            null
        } else {
            {
                IconButton(onClick = actions.onClearSearchText) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.browse_cd_clear_search))
                }
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(
            onSearch = {
                actions.onSubmitSearch()
                keyboard?.hide()
            },
        ),
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

/** Before a search: recent searches, genres, countries and popular stations. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StartPage(
    state: BrowseContentState,
    actions: BrowseActions,
    onPlay: (Station) -> Unit,
    onShowVariants: (StationRow) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val countries = rememberCountryCodes()
    PullToRefreshBox(isRefreshing = state.isPopularRefreshing, onRefresh = actions.onRefresh) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val columns = if (maxWidth >= 600.dp) 6 else 2
            LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = listPadding) {
                if (state.recentSearches.isNotEmpty()) {
                    item(key = "recent_title") {
                        SectionTitle(stringResource(R.string.browse_recent_title)) {
                            TextButton(onClick = actions.onClearRecents) {
                                Text(stringResource(R.string.browse_recent_clear))
                            }
                        }
                    }
                    items(state.recentSearches, key = { "recent:$it" }, contentType = { "recent" }) { term ->
                        RecentSearchRow(
                            term = term,
                            onClick = {
                                focusManager.clearFocus()
                                actions.onSearchFor(term)
                            },
                            onRemove = { actions.onRemoveRecent(term) },
                        )
                    }
                }
                item(key = "genres_title") { SectionTitle(stringResource(R.string.browse_genres_title)) }
                items(genres.filter { it.icon != null }.chunked(columns), key = { "genres:${it.first().tag}" }) { line ->
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        line.forEach { genre ->
                            GenreTile(genre, onClick = { actions.onGenreSelected(genre.tag) }, Modifier.weight(1f))
                        }
                    }
                }
                item(key = "countries_title") { SectionTitle(stringResource(R.string.browse_countries_title)) }
                item(key = "countries") {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(countries, key = { it }) { code ->
                            SuggestionChip(
                                onClick = { actions.onCountrySelected(code) },
                                label = { Text("${flagEmoji(code)}  ${rememberCountryName(code).orEmpty()}") },
                                colors = SuggestionChipDefaults.suggestionChipColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                    labelColor = MaterialTheme.colorScheme.onSurface,
                                ),
                                border = null,
                            )
                        }
                    }
                }
                if (!state.directoryAvailable) {
                    item(key = "offline") { OfflineNotice(actions.onRefresh) }
                }
                val popular = state.popular
                if (popular != null) {
                    item(key = "popular_title") { SectionTitle(stringResource(R.string.browse_popular_title)) }
                    if (popular.hiddenInsecure > 0) {
                        item(key = "hidden") { HiddenInsecureNotice(popular.hiddenInsecure) }
                    }
                    stationRows(popular.rows, state, actions, onPlay, onShowVariants)
                }
                item(key = "keyboard") { KeyboardSpacer() }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ResultList(
    state: BrowseContentState,
    results: SearchResults,
    actions: BrowseActions,
    onPlay: (Station) -> Unit,
    onShowVariants: (StationRow) -> Unit,
) {
    val listState = rememberLazyListState()
    // A new search starts at the top, within the same frame as its results. Additions to the
    // same search leave the position alone.
    var shownGeneration by rememberSaveable { mutableIntStateOf(results.generation) }
    SideEffect {
        if (shownGeneration != results.generation) {
            shownGeneration = results.generation
            listState.requestScrollToItem(0)
        }
    }
    PullToRefreshBox(isRefreshing = state.search.isRefreshing, onRefresh = actions.onRefresh) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().testTag(RESULT_LIST_TAG),
            contentPadding = listPadding,
        ) {
            if (!state.directoryAvailable) {
                item(key = "offline") { OfflineNotice(actions.onRefresh) }
            }
            if (results.rows.isNotEmpty()) {
                item(key = "count") { ResultCount(results) }
            } else if (state.directoryAvailable) {
                item(key = "empty") { NothingFound(state, results, actions) }
            }
            if (results.hiddenInsecure > 0) {
                item(key = "hidden") { HiddenInsecureNotice(results.hiddenInsecure) }
            }
            stationRows(results.rows, state, actions, onPlay, onShowVariants)
            if (results.similar.isNotEmpty()) {
                item(key = "similar_title") { SectionTitle(stringResource(R.string.browse_similar_title)) }
                stationRows(results.similar, state, actions, onPlay, onShowVariants, keyPrefix = "similar")
            }
            item(key = "keyboard") { KeyboardSpacer() }
        }
    }
}

private fun LazyListScope.stationRows(
    rows: List<StationRow>,
    state: BrowseContentState,
    actions: BrowseActions,
    onPlay: (Station) -> Unit,
    onShowVariants: (StationRow) -> Unit,
    keyPrefix: String = "station",
) {
    items(rows, key = { "$keyPrefix:${it.key}" }, contentType = { "station" }) { row ->
        StationListRow(
            row = row,
            isFavorite = remember(row, state.favorites) { state.favorites.matching(row).isNotEmpty() },
            onClick = { onPlay(row.station) },
            onShowVariants = { onShowVariants(row) },
            onToggleFavorite = { actions.onToggleFavorite(row) },
        )
    }
}

@Composable
private fun ResultCount(results: SearchResults) {
    val count = results.rows.size
    Text(
        text = results.moreThan?.let { stringResource(R.string.browse_station_count_more, it) }
            ?: pluralStringResource(R.plurals.browse_station_count, count, count),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
    )
}

@Composable
private fun NothingFound(state: BrowseContentState, results: SearchResults, actions: BrowseActions) {
    val query = results.request.query
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = if (query.isEmpty()) {
                stringResource(R.string.browse_empty_title)
            } else {
                stringResource(R.string.browse_empty_title_for, query)
            },
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics {
                heading()
                liveRegion = LiveRegionMode.Polite
            },
        )
        val country = results.request.countryCode
        val genre = results.request.tag
        if (country != null || genre != null) {
            HintText(stringResource(R.string.browse_empty_filters))
            country?.let {
                OutlinedButton(onClick = { actions.onCountrySelected(null) }) {
                    Text(stringResource(R.string.browse_cd_remove_filter, rememberCountryName(it).orEmpty()))
                }
            }
            genre?.let {
                OutlinedButton(onClick = { actions.onGenreSelected(null) }) {
                    Text(stringResource(R.string.browse_cd_remove_filter, genreName(it)))
                }
            }
        }
        if (query.isNotEmpty()) {
            HintText(stringResource(R.string.browse_empty_spelling))
            if (!state.stationMirrorEnabled) HintText(stringResource(R.string.browse_mirror_hint))
        }
    }
}

@Composable
private fun HintText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun OfflineNotice(onRetry: () -> Unit) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(
            text = stringResource(R.string.browse_offline),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
        TextButton(onClick = onRetry) { Text(stringResource(R.string.browse_retry)) }
    }
}

@Composable
private fun HiddenInsecureNotice(count: Int) {
    Text(
        text = pluralStringResource(R.plurals.browse_hidden_insecure, count, count),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    )
}

@Composable
private fun SectionTitle(text: String, action: @Composable () -> Unit = {}) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        action()
    }
}

@Composable
private fun RecentSearchRow(term: String, onClick: () -> Unit, onRemove: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.History, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = term,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
        )
        IconButton(onClick = onRemove) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.browse_cd_recent_remove, term),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun GenreTile(genre: Genre, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            genre.icon?.let { Icon(it, contentDescription = null, tint = MaterialTheme.colorScheme.primary) }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(genre.labelRes),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Lets the last lines be scrolled out from under the keyboard without resizing the list. */
@Composable
private fun KeyboardSpacer() {
    Spacer(modifier = Modifier.windowInsetsBottomHeight(WindowInsets.ime))
}

private val LOADING_BAR_HEIGHT = 3.dp

/** Room for the floating mini player. */
private val listPadding = PaddingValues(bottom = 140.dp)
