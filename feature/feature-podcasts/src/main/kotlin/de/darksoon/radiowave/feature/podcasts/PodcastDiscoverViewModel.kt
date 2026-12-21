// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.discover.ChartPodcast
import de.darksoon.radiowave.core.podcast.discover.DiscoverSettings
import de.darksoon.radiowave.core.podcast.discover.FollowedShow
import de.darksoon.radiowave.core.podcast.discover.FollowedShows
import de.darksoon.radiowave.core.podcast.discover.PodcastDiscovery
import de.darksoon.radiowave.core.podcast.discover.PodcastGenre
import de.darksoon.radiowave.core.podcast.discover.PodcastRecommendations
import de.darksoon.radiowave.core.podcast.discover.PodcastSignals
import de.darksoon.radiowave.core.podcast.discover.PodcastSignalsStore
import de.darksoon.radiowave.core.podcast.discover.PodrollPreview
import de.darksoon.radiowave.core.podcast.discover.PodrollPreviewLoader
import de.darksoon.radiowave.core.podcast.net.UnmeteredCheck
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

/** The chart under the genre chips. */
data class DiscoverChartState(
    /** null: the overall top list. */
    val genre: PodcastGenre? = null,
    val items: List<ChartPodcast> = emptyList(),
    val isLoading: Boolean = true,
    val failed: Boolean = false,
    /** Loading failed: an older copy is shown. */
    val isStale: Boolean = false,
    val fetchedAtMs: Long? = null,
    /** Display name of the storefront the list comes from. */
    val countryName: String = "",
)

/** Top shows of a genre many followed podcasts belong to, minus the followed ones. */
data class GenreSuggestion(val genre: PodcastGenre, val items: List<ChartPodcast>)

/** Shows a followed podcast recommends in its feed (podroll). */
data class PodrollSuggestion(val sourceTitle: String, val items: List<PodrollPreview>)

data class DiscoverUiState(
    val chart: DiscoverChartState = DiscoverChartState(),
    /** Setting "Podcast suggestions". */
    val suggestionsEnabled: Boolean = true,
    /** Until the first result (the section shows a spinner, not "nothing found"). */
    val suggestionsLoading: Boolean = true,
    val genreSuggestions: List<GenreSuggestion> = emptyList(),
    val podrollSuggestions: List<PodrollSuggestion> = emptyList(),
)

/** Where a tap in "Discover" leads. */
sealed interface DiscoverTarget {
    data class Detail(val podcastId: Long) : DiscoverTarget
    data class Preview(val feedUrl: String?, val appleId: Long?, val genreId: Int?) : DiscoverTarget
}

internal fun countryName(code: String): String = try {
    Locale.Builder().setRegion(code.uppercase(Locale.ROOT)).build().displayCountry.ifEmpty { code.uppercase(Locale.ROOT) }
} catch (e: java.util.IllformedLocaleException) {
    code.uppercase(Locale.ROOT)
}

/**
 * "Discover" in the podcasts tab: Apple's charts by country and genre, and suggestions that
 * are worked out on the device. The list of followed podcasts is never sent anywhere — Apple
 * only gets country and genre id. Suggestions load only once their section is on screen and
 * the setting allows it; recommended feeds are not fetched on metered connections.
 */
@OptIn(FlowPreview::class)
@HiltViewModel
class PodcastDiscoverViewModel @Inject constructor(
    private val discovery: PodcastDiscovery,
    private val signalsStore: PodcastSignalsStore,
    private val previews: PodrollPreviewLoader,
    private val settings: DiscoverSettings,
    private val unmetered: UnmeteredCheck,
    repository: PodcastRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(DiscoverUiState())
    val state: StateFlow<DiscoverUiState> = _state.asStateFlow()

    private var selectedGenre: PodcastGenre? = null
    private var chartJob: Job? = null
    private val suggestionsVisible = MutableStateFlow(false)

    // Only what discovery depends on: progress updates change unplayed counts constantly.
    private val shows: StateFlow<List<FollowedShow>?> = repository.observePodcasts()
        .map { list -> list.map { FollowedShow(it.id, it.title, it.feedUrl) } }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val followed: StateFlow<FollowedShows> = combine(shows.filterNotNull(), signalsStore.signals.filterNotNull()) { list, signals ->
        FollowedShows.of(list, signals)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, FollowedShows.NONE)

    private val targetChannel = Channel<DiscoverTarget>(Channel.BUFFERED)
    val targets: Flow<DiscoverTarget> = targetChannel.receiveAsFlow()

    init {
        viewModelScope.launch { signalsStore.load() }
        startChartLoad(forceRefresh = false)
        viewModelScope.launch {
            settings.suggestionsEnabled.collect { enabled -> _state.update { it.copy(suggestionsEnabled = enabled) } }
        }
        viewModelScope.launch {
            // Nothing is loaded before the section was on screen once.
            suggestionsVisible.filter { it }.collectLatest {
                combine(shows.filterNotNull(), signalsStore.signals.filterNotNull(), settings.suggestionsEnabled) { list, signals, enabled ->
                    Triple(list, signals, enabled)
                }
                    .debounce(SUGGESTION_DEBOUNCE_MS)
                    .distinctUntilChanged()
                    .collectLatest { (list, signals, enabled) ->
                        if (enabled) {
                            updateSuggestions(list, signals)
                        } else {
                            _state.update { it.copy(genreSuggestions = emptyList(), podrollSuggestions = emptyList(), suggestionsLoading = false) }
                        }
                    }
            }
        }
    }

    /** Called when the suggestions section first comes on screen. */
    fun onSuggestionsVisible() {
        suggestionsVisible.value = true
    }

    fun selectGenre(genre: PodcastGenre?) {
        if (genre == selectedGenre && !_state.value.chart.failed) return
        selectedGenre = genre
        startChartLoad(forceRefresh = false)
    }

    fun retry() = startChartLoad(forceRefresh = true)

    private fun startChartLoad(forceRefresh: Boolean) {
        chartJob?.cancel()
        val genre = selectedGenre
        chartJob = viewModelScope.launch { loadChart(genre, forceRefresh) }
    }

    private suspend fun loadChart(genre: PodcastGenre?, forceRefresh: Boolean) {
        _state.update { current ->
            // Keep the old list while the same chart reloads; a new genre starts empty.
            val items = if (current.chart.genre == genre) current.chart.items else emptyList()
            current.copy(chart = current.chart.copy(genre = genre, items = items, isLoading = true, failed = false))
        }
        try {
            val result = discovery.chart(genre, forceRefresh)
            _state.update {
                it.copy(
                    chart = DiscoverChartState(
                        genre = genre,
                        items = result.items,
                        isLoading = false,
                        isStale = result.isStale,
                        fetchedAtMs = result.fetchedAtMs,
                        countryName = countryName(result.country),
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update {
                it.copy(chart = DiscoverChartState(genre = genre, isLoading = false, failed = true, countryName = countryName(discovery.country)))
            }
        }
    }

    private suspend fun updateSuggestions(list: List<FollowedShow>, signals: Map<Long, PodcastSignals>) {
        if (list.isEmpty()) {
            _state.update { it.copy(genreSuggestions = emptyList(), podrollSuggestions = emptyList(), suggestionsLoading = false) }
            return
        }
        _state.update { it.copy(suggestionsLoading = true) }
        val followedShows = FollowedShows.of(list, signals)
        val genres = PodcastRecommendations.topGenres(list.mapNotNull { signals[it.id] }, max = MAX_SUGGESTED_GENRES)
        val genreRows = genres.mapNotNull { genre ->
            val chart = try {
                discovery.chart(genre)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@mapNotNull null
            }
            followedShows.filterChart(chart.items).take(MAX_ROW_ITEMS).takeIf { it.isNotEmpty() }?.let { GenreSuggestion(genre, it) }
        }
        _state.update { it.copy(genreSuggestions = genreRows) }

        val candidates = PodcastRecommendations.podrollCandidates(
            signals = signals,
            order = list.map { it.id },
            followedFeedUrls = list.map { it.feedUrl },
            max = MAX_PODROLL,
        )
        if (candidates.isEmpty()) {
            _state.update { it.copy(podrollSuggestions = emptyList(), suggestionsLoading = false) }
            return
        }
        val sourceOf = candidates.associate { it.feedUrl to it.sourcePodcastId }
        val titlesById = list.associate { it.id to it.title }
        // Recommended feeds are fetched automatically only on Wi-Fi/Ethernet; otherwise cached ones show.
        val allowNetwork = runCatching { unmetered.isUnmetered() }.getOrDefault(false)
        var first = true
        previews.previews(candidates.map { it.feedUrl }, allowNetwork).collect { loaded ->
            val rows = followedShows.filterPreviews(loaded)
                .groupBy { sourceOf[it.feedUrl] }
                .mapNotNull { (sourceId, items) -> titlesById[sourceId]?.let { PodrollSuggestion(it, items) } }
                .take(MAX_PODROLL_SOURCES)
            _state.update { it.copy(podrollSuggestions = rows, suggestionsLoading = if (first) allowNetwork else it.suggestionsLoading) }
            first = false
        }
        _state.update { it.copy(suggestionsLoading = false) }
    }

    /** Followed (by Apple id) → its page; otherwise the preview, which looks up the feed. */
    fun openChart(item: ChartPodcast) {
        val target = followed.value.podcastIdOf(item)?.let { DiscoverTarget.Detail(it) }
            ?: DiscoverTarget.Preview(feedUrl = null, appleId = item.collectionId, genreId = item.genreId)
        viewModelScope.launch { targetChannel.send(target) }
    }

    fun openPodroll(preview: PodrollPreview) {
        val target = followed.value.podcastIdOfFeed(preview.feedUrl)?.let { DiscoverTarget.Detail(it) }
            ?: DiscoverTarget.Preview(feedUrl = preview.feedUrl, appleId = null, genreId = null)
        viewModelScope.launch { targetChannel.send(target) }
    }

    private companion object {
        const val SUGGESTION_DEBOUNCE_MS = 400L
        const val MAX_SUGGESTED_GENRES = 3
        const val MAX_ROW_ITEMS = 15
        const val MAX_PODROLL = 12
        const val MAX_PODROLL_SOURCES = 3
    }
}
