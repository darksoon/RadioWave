// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.data.SubscribeResult
import de.darksoon.radiowave.core.podcast.discover.ChartPodcast
import de.darksoon.radiowave.core.podcast.discover.PodcastDiscovery
import de.darksoon.radiowave.core.podcast.discover.PodcastGenre
import de.darksoon.radiowave.core.podcast.discover.PodcastRecommendations
import de.darksoon.radiowave.core.podcast.discover.PodcastSignals
import de.darksoon.radiowave.core.podcast.discover.PodcastSignalsStore
import de.darksoon.radiowave.core.podcast.discover.PodrollPreview
import de.darksoon.radiowave.core.podcast.discover.PodrollPreviewLoader
import de.darksoon.radiowave.core.podcast.model.Podcast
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
    /** Offline: an older copy is shown. */
    val isStale: Boolean = false,
    val fetchedAtMs: Long? = null,
)

/** Top shows of a genre many followed podcasts belong to, minus the followed ones. */
data class GenreSuggestion(val genre: PodcastGenre, val items: List<ChartPodcast>)

/** Shows a followed podcast recommends in its feed (podroll). */
data class PodrollSuggestion(val sourceTitle: String, val items: List<PodrollPreview>)

data class DiscoverUiState(
    val chart: DiscoverChartState = DiscoverChartState(),
    val genreSuggestions: List<GenreSuggestion> = emptyList(),
    val podrollSuggestions: List<PodrollSuggestion> = emptyList(),
    /** Display name of the chart country (device region). */
    val countryName: String = "",
    /** Key of the entry being looked up / followed ([chartKey] or the feed URL). */
    val openingKey: String? = null,
)

internal fun chartKey(item: ChartPodcast) = "apple:${item.collectionId}"

private fun countryName(code: String): String = try {
    Locale.Builder().setRegion(code.uppercase(Locale.ROOT)).build().displayCountry.ifEmpty { code.uppercase(Locale.ROOT) }
} catch (e: java.util.IllformedLocaleException) {
    code.uppercase(Locale.ROOT)
}

/**
 * "Discover" in the podcasts tab: Apple's charts by country and genre, and suggestions that
 * are worked out on the device. The list of followed podcasts is never sent anywhere — Apple
 * only gets country and genre id, exactly as when a genre chip is tapped.
 */
@OptIn(FlowPreview::class)
@HiltViewModel
class PodcastDiscoverViewModel @Inject constructor(
    private val discovery: PodcastDiscovery,
    private val signalsStore: PodcastSignalsStore,
    private val previews: PodrollPreviewLoader,
    private val repository: PodcastRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(
        DiscoverUiState(countryName = countryName(discovery.country)),
    )
    val state: StateFlow<DiscoverUiState> = _state.asStateFlow()

    private var selectedGenre: PodcastGenre? = null
    private var chartJob: Job? = null

    private val podcasts: StateFlow<List<Podcast>?> = repository.observePodcasts()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Apple ids and titles of followed shows (for the "following" tick and filtering). */
    val followed: StateFlow<FollowedShows> = combine(podcasts.filterNotNull(), signalsStore.signals.filterNotNull()) { list, signals ->
        FollowedShows(
            appleIds = list.mapNotNull { podcast -> signals[podcast.id]?.appleId?.let { it to podcast.id } }.toMap(),
            titles = list.associate { PodcastRecommendations.titleKeyOf(it.title) to it.id }.filterKeys { it.isNotEmpty() },
            feedUrls = list.associate { it.feedUrl to it.id },
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, FollowedShows())

    private val messageChannel = Channel<PodcastMessage>(Channel.BUFFERED)
    val messages: Flow<PodcastMessage> = messageChannel.receiveAsFlow()

    private val openChannel = Channel<Long>(Channel.BUFFERED)
    val openPodcast: Flow<Long> = openChannel.receiveAsFlow()

    init {
        viewModelScope.launch { signalsStore.load() }
        startChartLoad(forceRefresh = false)
        viewModelScope.launch {
            // Only what suggestions depend on: progress updates change unplayed counts constantly.
            val shows = podcasts.filterNotNull()
                .map { list -> list.map { FollowedShow(it.id, it.title, it.feedUrl) } }
                .distinctUntilChanged()
            combine(shows, signalsStore.signals.filterNotNull()) { list, signals -> list to signals }
                .debounce(SUGGESTION_DEBOUNCE_MS)
                .distinctUntilChanged()
                .collectLatest { (list, signals) -> updateSuggestions(list, signals) }
        }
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
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(chart = DiscoverChartState(genre = genre, isLoading = false, failed = true)) }
        }
    }

    private suspend fun updateSuggestions(list: List<FollowedShow>, signals: Map<Long, PodcastSignals>) {
        if (list.isEmpty()) {
            _state.update { it.copy(genreSuggestions = emptyList(), podrollSuggestions = emptyList()) }
            return
        }
        val followedSignals = list.mapNotNull { signals[it.id] }
        val appleIds = followedSignals.mapNotNull { it.appleId }.toSet()
        val titles = list.map { it.title }

        val genres = PodcastRecommendations.topGenres(followedSignals, max = MAX_SUGGESTED_GENRES)
        val genreRows = genres.mapNotNull { genre ->
            val chart = try {
                discovery.chart(genre)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@mapNotNull null
            }
            val items = PodcastRecommendations.withoutFollowed(chart.items, appleIds, titles).take(MAX_ROW_ITEMS)
            items.takeIf { it.isNotEmpty() }?.let { GenreSuggestion(genre, it) }
        }
        _state.update { it.copy(genreSuggestions = genreRows) }

        val candidates = PodcastRecommendations.podrollCandidates(
            signals = signals,
            order = list.map { it.id },
            followedFeedUrls = list.map { it.feedUrl },
            max = MAX_PODROLL,
        )
        if (candidates.isEmpty()) {
            _state.update { it.copy(podrollSuggestions = emptyList()) }
            return
        }
        val loaded = previews.load(candidates.map { it.feedUrl }).associateBy { it.feedUrl }
        val titlesById = list.associate { it.id to it.title }
        val followedTitleKeys = titles.map(PodcastRecommendations::titleKeyOf).toSet()
        val rows = candidates
            .mapNotNull { candidate -> loaded[candidate.feedUrl]?.let { candidate.sourcePodcastId to it } }
            // The same show under a slightly different URL than the one followed.
            .filterNot { (_, preview) -> PodcastRecommendations.titleKeyOf(preview.title) in followedTitleKeys }
            .groupBy({ it.first }, { it.second })
            .mapNotNull { (sourceId, items) -> titlesById[sourceId]?.let { PodrollSuggestion(it, items) } }
            .take(MAX_PODROLL_SOURCES)
        _state.update { it.copy(podrollSuggestions = rows) }
    }

    /** Opens a chart entry: looks up its feed (only now) and follows it, or opens it if followed. */
    fun openChart(item: ChartPodcast) {
        val known = followed.value.podcastIdOf(item)
        if (known != null) {
            viewModelScope.launch { openChannel.send(known) }
            return
        }
        if (_state.value.openingKey != null) return
        viewModelScope.launch {
            _state.update { it.copy(openingKey = chartKey(item)) }
            try {
                val result = try {
                    discovery.lookup(item.collectionId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    messageChannel.send(PodcastMessage.DiscoverFailed)
                    return@launch
                }
                if (result == null) {
                    messageChannel.send(PodcastMessage.DiscoverNoFeed)
                    return@launch
                }
                val podcastId = subscribe(result.feedUrl) ?: return@launch
                signalsStore.rememberAppleEntry(podcastId, item.collectionId, item.genreId ?: result.appleGenreId)
                openChannel.send(podcastId)
            } finally {
                _state.update { it.copy(openingKey = null) }
            }
        }
    }

    /** Follows a podroll recommendation; its feed comes straight from the publisher. */
    fun openPodroll(preview: PodrollPreview) {
        followed.value.feedUrls[preview.feedUrl]?.let { id ->
            viewModelScope.launch { openChannel.send(id) }
            return
        }
        if (_state.value.openingKey != null) return
        viewModelScope.launch {
            _state.update { it.copy(openingKey = preview.feedUrl) }
            try {
                subscribe(preview.feedUrl)?.let { openChannel.send(it) }
            } finally {
                _state.update { it.copy(openingKey = null) }
            }
        }
    }

    private suspend fun subscribe(feedUrl: String): Long? = when (val outcome = repository.subscribe(feedUrl)) {
        is SubscribeResult.Subscribed -> outcome.podcastId
        is SubscribeResult.AlreadySubscribed -> outcome.podcastId
        is SubscribeResult.Failed -> {
            messageChannel.send(PodcastMessage.Feed(outcome.error, outcome.httpCode))
            null
        }
    }

    private companion object {
        const val SUGGESTION_DEBOUNCE_MS = 400L
        const val MAX_SUGGESTED_GENRES = 3
        const val MAX_ROW_ITEMS = 15
        const val MAX_PODROLL = 12
        const val MAX_PODROLL_SOURCES = 3
    }
}

private data class FollowedShow(val id: Long, val title: String, val feedUrl: String)

/** Followed shows by Apple id, normalised title and feed URL (each to the podcast id). */
data class FollowedShows(
    val appleIds: Map<Long, Long> = emptyMap(),
    val titles: Map<String, Long> = emptyMap(),
    val feedUrls: Map<String, Long> = emptyMap(),
) {
    fun podcastIdOf(item: ChartPodcast): Long? =
        appleIds[item.collectionId] ?: titles[PodcastRecommendations.titleKeyOf(item.title)]

    fun contains(item: ChartPodcast): Boolean = podcastIdOf(item) != null
}
