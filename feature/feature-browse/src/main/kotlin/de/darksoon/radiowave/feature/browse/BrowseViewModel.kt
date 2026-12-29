// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.browse

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.OfflineFirstStationRepository
import de.darksoon.radiowave.core.data.repository.RecentRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.data.search.RecentSearchStore
import de.darksoon.radiowave.core.data.search.SearchCandidates
import de.darksoon.radiowave.core.data.search.SearchRequest
import de.darksoon.radiowave.core.data.search.StationSearch
import de.darksoon.radiowave.core.data.voice.VoiceSearchResolver
import de.darksoon.radiowave.core.model.SimilarStationsResult
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.RadioPlayerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject

/**
 * Drives the search screen: text, filters and sort order go to the [SearchController]; the
 * start page shows recent searches and popular stations.
 */
@HiltViewModel
class BrowseViewModel @Inject constructor(
    private val savedState: SavedStateHandle,
    private val stationRepository: StationRepository,
    private val favoriteRepository: FavoriteRepository,
    private val recentRepository: RecentRepository,
    private val playerManager: RadioPlayerManager,
    private val settingsRepository: SettingsRepository,
    private val recentSearchStore: RecentSearchStore,
    stationSearch: StationSearch,
) : ViewModel() {

    /**
     * The search field's content. Compose state instead of a flow: the field must see each
     * letter in the same frame, or the cursor jumps while typing fast.
     */
    var searchText by mutableStateOf(savedState.get<String>(KEY_TEXT).orEmpty().let { TextFieldValue(it, TextRange(it.length)) })
        private set

    private val _selectedCountry = MutableStateFlow(savedState.get<String>(KEY_COUNTRY))
    val selectedCountry: StateFlow<String?> = _selectedCountry.asStateFlow()

    /** Radio Browser tag. */
    private val _selectedGenre = MutableStateFlow(savedState.get<String>(KEY_GENRE))
    val selectedGenre: StateFlow<String?> = _selectedGenre.asStateFlow()

    /** Live flag for showing HTTP-only streams. */
    val showInsecureStreams: StateFlow<Boolean> = settingsRepository.showInsecureStreams
        .stateIn(viewModelScope, SharingStarted.Eagerly, settingsRepository.initialSnapshotBlocking().showInsecureStreams)

    /** False after a directory request failed, until the next one succeeds. */
    val directoryAvailable: StateFlow<Boolean> =
        (stationRepository as? OfflineFirstStationRepository)?.directoryAvailable
            ?: MutableStateFlow(true)

    /** Whether the whole directory is stored on the device; without it a hint is shown. */
    val stationMirrorEnabled: StateFlow<Boolean> = settingsRepository.data
        .map { it.stationMirrorEnabled }
        .distinctUntilChanged()
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            settingsRepository.initialSnapshotBlocking().stationMirrorEnabled,
        )

    val recentSearches: StateFlow<List<String>> = recentSearchStore.terms
        .catch { emit(emptyList()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    internal val favorites: StateFlow<FavoriteIndex> = favoriteRepository.getFavorites()
        .map { FavoriteIndex(it) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FavoriteIndex())

    private var displayLocale: Locale = Locale.getDefault()

    private val controller = SearchController(
        scope = viewModelScope,
        worker = Dispatchers.Default,
        showInsecure = showInsecureStreams,
        rankingContext = ::loadRankingContext,
        initialSort = SortOption.entries.firstOrNull { it.name == savedState.get<String>(KEY_SORT) } ?: SortOption.POPULARITY,
        findSimilar = { station ->
            (stationRepository.findSimilarStations(station) as? SimilarStationsResult.Found)
                ?.items.orEmpty()
                .map { it.station }
        },
        // Comparing names of a few hundred stations is too much work for the main thread.
        search = { request, forceRefresh -> stationSearch.search(request, forceRefresh).flowOn(Dispatchers.Default) },
    )
    val searchState: StateFlow<SearchState> = controller.state

    private val topStations = MutableStateFlow<List<Station>>(emptyList())
    private var topStationsJob: Job? = null

    /** Popular stations of the start page. */
    val popular: StateFlow<SearchResults?> = combine(topStations, showInsecureStreams) { stations, showInsecure -> stations to showInsecure }
        .map { (stations, showInsecure) ->
            if (stations.isEmpty()) return@map null
            val context = loadRankingContext()
            withContext(Dispatchers.Default) {
                val all = buildSearchResults(
                    request = SearchRequest(),
                    candidates = SearchCandidates(stations, isFinal = true),
                    sortOption = SortOption.POPULARITY,
                    showInsecure = showInsecure,
                    context = context,
                    generation = 0,
                )
                all.copy(rows = all.rows.take(MAX_POPULAR))
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _popularRefreshing = MutableStateFlow(false)
    val popularRefreshing: StateFlow<Boolean> = _popularRefreshing.asStateFlow()

    init {
        loadTopStations(forceRefresh = false)
        search(immediate = true)
    }

    fun onSearchTextChange(value: TextFieldValue) {
        val changed = value.text != searchText.text
        searchText = value
        if (changed) search(immediate = false)
    }

    /** Fills in a whole term, e.g. from the recent searches. */
    fun searchFor(term: String) {
        searchText = TextFieldValue(term, TextRange(term.length))
        rememberSearch(term)
        search(immediate = true)
    }

    fun clearSearchText() {
        searchText = TextFieldValue()
        search(immediate = true)
    }

    /** The keyboard's search key. */
    fun submitSearch() {
        rememberSearch(searchText.text)
        saveInput()
        controller.submit(currentRequest(), retry = !directoryAvailable.value)
    }

    fun selectGenre(tag: String?) {
        _selectedGenre.value = tag?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        search(immediate = true)
    }

    /** A genre picked outside the search screen starts a new search, nothing typed before applies. */
    fun openGenre(tag: String) {
        searchText = TextFieldValue()
        _selectedCountry.value = null
        selectGenre(tag)
    }

    fun selectCountry(countryCode: String?) {
        _selectedCountry.value = countryCode
        search(immediate = true)
    }

    fun sortBy(option: SortOption) {
        savedState[KEY_SORT] = option.name
        controller.sortBy(option)
    }

    /** The app language can differ from the system's; only the screen knows it reliably. */
    fun onLocaleChanged(locale: Locale) {
        if (locale == displayLocale) return
        displayLocale = locale
        controller.onLocaleChanged()
    }

    fun refresh() {
        if (searchState.value.results == null) loadTopStations(forceRefresh = true)
        controller.refresh()
    }

    fun removeRecentSearch(term: String) {
        viewModelScope.launch { recentSearchStore.remove(term) }
    }

    fun clearRecentSearches() {
        viewModelScope.launch { recentSearchStore.clear() }
    }

    /** The user picked the quality [stream] of the line [row], not just the station. */
    fun playStream(row: StationRow, stream: Station) = play(stream, pickedFrom = row.variants)

    fun playStation(station: Station) = play(station, pickedFrom = null)

    private fun play(station: Station, pickedFrom: List<Station>?) {
        // A search that led to a station is worth offering again.
        searchState.value.results?.request?.query?.let(::rememberSearch)
        viewModelScope.launch {
            recentRepository.addRecentStation(station)
            playerManager.playStation(station, pickedFrom = pickedFrom)
        }
    }

    /** A line is a favourite when any of its streams is one; removing takes out all of them. */
    fun toggleFavorite(row: StationRow) {
        viewModelScope.launch {
            val all = favoriteRepository.getFavorites().first()
            val matching = withContext(Dispatchers.Default) { FavoriteIndex(all).matching(row) }
            if (matching.isEmpty()) {
                favoriteRepository.toggleFavorite(row.station)
            } else {
                matching.forEach { favoriteRepository.removeFavorite(it.uuid) }
            }
        }
    }

    private fun search(immediate: Boolean) {
        saveInput()
        controller.request(currentRequest(), immediate = immediate)
    }

    private fun currentRequest() = SearchRequest(searchText.text, _selectedCountry.value, _selectedGenre.value)

    private fun saveInput() {
        savedState[KEY_TEXT] = searchText.text
        savedState[KEY_COUNTRY] = _selectedCountry.value
        savedState[KEY_GENRE] = _selectedGenre.value
    }

    private fun rememberSearch(term: String) {
        viewModelScope.launch { recentSearchStore.add(term) }
    }

    private fun loadTopStations(forceRefresh: Boolean) {
        topStationsJob?.cancel()
        _popularRefreshing.value = forceRefresh
        topStationsJob = viewModelScope.launch {
            stationRepository.getTopStations(forceRefresh)
                .catch { }
                .collectLatest { stations ->
                    // The stored list comes first; skip it when the fresh one follows at once.
                    if (topStations.value.isEmpty()) delay(SearchController.DIRECTORY_GRACE_MS)
                    topStations.value = stations.take(MAX_TOP)
                }
            _popularRefreshing.value = false
        }
    }

    private suspend fun loadRankingContext() = RankingContext(
        user = VoiceSearchResolver.defaultUserContext(),
        favoriteIds = favoriteRepository.getFavorites().first().mapTo(HashSet()) { it.uuid },
        recentIds = recentRepository.getRecentStations(limit = 20).first().mapTo(HashSet()) { it.uuid },
        locale = displayLocale,
    )

    private companion object {
        const val KEY_TEXT = "search_text"
        const val KEY_COUNTRY = "search_country"
        const val KEY_GENRE = "search_genre"
        const val KEY_SORT = "search_sort"
        const val MAX_TOP = 60
        const val MAX_POPULAR = 50
    }
}
