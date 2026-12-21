// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.darksoon.radiowave.core.podcast.data.FeedPreview
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.data.PreviewResult
import de.darksoon.radiowave.core.podcast.data.SubscribeResult
import de.darksoon.radiowave.core.podcast.discover.PodcastDiscovery
import de.darksoon.radiowave.core.podcast.discover.PodcastRecommendations
import de.darksoon.radiowave.core.podcast.discover.PodcastSignalsStore
import de.darksoon.radiowave.core.podcast.feed.ParsedEpisode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PodcastPreviewUiState(
    val isLoading: Boolean = true,
    /** Loading failed; [error] says why. */
    val error: PodcastMessage? = null,
    val title: String? = null,
    val author: String? = null,
    val description: String? = null,
    val artworkUrl: String? = null,
    val episodes: List<ParsedEpisode> = emptyList(),
    val isSubscribing: Boolean = false,
)

/**
 * A show before following it: the feed is loaded into memory only (nothing is stored); for a
 * chart entry the feed address is looked up at Apple first. "Follow" stores exactly the copy
 * shown here, without loading the feed again.
 */
@HiltViewModel
class PodcastPreviewViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: PodcastRepository,
    private val discovery: PodcastDiscovery,
    private val signals: PodcastSignalsStore,
) : ViewModel() {

    private val feedUrlArg: String? = savedStateHandle.get<String>(PREVIEW_FEED_ARG)?.takeIf { it.isNotBlank() }
    private val appleId: Long? = savedStateHandle.get<Long>(PREVIEW_APPLE_ARG)?.takeIf { it > 0 }
    private var genreId: Int? = savedStateHandle.get<Int>(PREVIEW_GENRE_ARG)?.takeIf { it > 0 }

    private val _state = MutableStateFlow(PodcastPreviewUiState())
    val state: StateFlow<PodcastPreviewUiState> = _state.asStateFlow()

    private val openChannel = Channel<Long>(Channel.BUFFERED)
    /** Followed (or already followed): open the podcast page instead. */
    val openPodcast: Flow<Long> = openChannel.receiveAsFlow()

    private val messageChannel = Channel<PodcastMessage>(Channel.BUFFERED)
    val messages: Flow<PodcastMessage> = messageChannel.receiveAsFlow()

    private var preview: FeedPreview? = null

    init {
        load()
    }

    fun retry() = load()

    private fun load() {
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true, error = null) }
            val feedUrl = feedUrlArg ?: lookupFeedUrl() ?: return@launch
            // Already followed (same feed despite http/https, "www." …): its own page.
            alreadyFollowed(feedUrl)?.let {
                openChannel.send(it)
                return@launch
            }
            when (val result = repository.loadPreview(feedUrl)) {
                is PreviewResult.Loaded -> {
                    preview = result.preview
                    val feed = result.preview.feed
                    _state.update {
                        it.copy(
                            isLoading = false,
                            title = feed.title,
                            author = feed.author,
                            description = feed.description,
                            artworkUrl = feed.artworkUrl,
                            episodes = feed.episodes
                                .sortedByDescending { episode -> episode.publishedAtMs ?: Long.MIN_VALUE }
                                .take(MAX_EPISODES),
                        )
                    }
                }
                is PreviewResult.Failed -> _state.update {
                    it.copy(isLoading = false, error = PodcastMessage.Feed(result.error, result.httpCode))
                }
            }
        }
    }

    private suspend fun lookupFeedUrl(): String? {
        val id = appleId ?: run {
            _state.update { it.copy(isLoading = false, error = PodcastMessage.DiscoverNoFeed) }
            return null
        }
        alreadyFollowedApple(id)?.let {
            openChannel.send(it)
            return null
        }
        val result = try {
            discovery.lookup(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(isLoading = false, error = PodcastMessage.DiscoverFailed) }
            return null
        }
        if (result == null) {
            _state.update { it.copy(isLoading = false, error = PodcastMessage.DiscoverNoFeed) }
            return null
        }
        if (genreId == null) genreId = result.appleGenreId
        return result.feedUrl
    }

    private suspend fun alreadyFollowed(feedUrl: String): Long? {
        val key = PodcastRecommendations.feedKey(feedUrl)
        return repository.observePodcasts().first().firstOrNull { PodcastRecommendations.feedKey(it.feedUrl) == key }?.id
    }

    private suspend fun alreadyFollowedApple(appleId: Long): Long? {
        val known = signals.load()
        val ids = repository.observePodcasts().first().map { it.id }.toSet()
        return known.entries.firstOrNull { it.key in ids && it.value.appleId == appleId }?.key
    }

    fun follow() {
        val loaded = preview ?: return
        if (_state.value.isSubscribing) return
        viewModelScope.launch {
            _state.update { it.copy(isSubscribing = true) }
            try {
                when (val outcome = repository.subscribePreview(loaded)) {
                    is SubscribeResult.Subscribed -> {
                        appleId?.let { signals.rememberAppleEntry(outcome.podcastId, it, genreId) }
                        openChannel.send(outcome.podcastId)
                    }
                    is SubscribeResult.AlreadySubscribed -> openChannel.send(outcome.podcastId)
                    is SubscribeResult.Failed -> messageChannel.send(PodcastMessage.Feed(outcome.error, outcome.httpCode))
                }
            } finally {
                _state.update { it.copy(isSubscribing = false) }
            }
        }
    }

    private companion object {
        const val MAX_EPISODES = 15
    }
}
