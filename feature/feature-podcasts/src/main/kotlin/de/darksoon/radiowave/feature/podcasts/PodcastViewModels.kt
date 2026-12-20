// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.darksoon.radiowave.core.player.RadioPlayerManager
import de.darksoon.radiowave.core.player.SleepTimerMode
import de.darksoon.radiowave.core.podcast.data.FeedError
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.data.RefreshSummary
import de.darksoon.radiowave.core.podcast.data.SubscribeResult
import de.darksoon.radiowave.core.podcast.model.Episode
import de.darksoon.radiowave.core.podcast.model.Podcast
import de.darksoon.radiowave.core.podcast.model.PodcastSearchResult
import de.darksoon.radiowave.core.podcast.playback.PodcastPlaybackState
import de.darksoon.radiowave.core.podcast.playback.PodcastPlayer
import de.darksoon.radiowave.core.podcast.search.PodcastSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** One-off UI messages (shown as snackbars). */
sealed interface PodcastMessage {
    data class Feed(val error: FeedError, val httpCode: Int? = null) : PodcastMessage
    data object AlreadySubscribed : PodcastMessage
    data class Refreshed(val summary: RefreshSummary) : PodcastMessage
    data object SearchFailed : PodcastMessage
}

/** Playback controls shared by the mini player and the episode player. */
@HiltViewModel
class PodcastPlaybackViewModel @Inject constructor(
    private val player: PodcastPlayer,
    private val playerManager: RadioPlayerManager,
) : ViewModel() {
    val state: StateFlow<PodcastPlaybackState> = player.state

    // One sleep timer for the whole app: it lives in RadioPlayerManager and pauses podcasts too.
    val sleepTimerMode: StateFlow<SleepTimerMode?> = playerManager.sleepTimerMode
    val sleepTimerEndsAtElapsedMs: StateFlow<Long?> = playerManager.sleepTimerEndsAtElapsedMs

    /** Pass `null` to cancel the timer. */
    fun setSleepTimer(minutes: Int?) = playerManager.setSleepTimer(minutes)
    /** Only while an episode plays (pausing it drops the timer again). */
    fun setSleepTimerUntilEpisodeEnd() {
        val current = player.state.value
        if (current.isPlaying || current.isBuffering) playerManager.setSleepTimerUntilEpisodeEnd()
    }

    fun play(episodeId: Long) = player.play(episodeId)
    fun togglePlayPause() = player.togglePlayPause()
    fun seekTo(positionMs: Long) = player.seekTo(positionMs)
    fun skipBack() { player.skipBack() }
    fun skipForward() { player.skipForward() }
    fun setSpeed(speed: Float) = player.setSpeed(speed)
    fun markPlayed() = player.markCurrentPlayedAndStop()
}

@HiltViewModel
class PodcastLibraryViewModel @Inject constructor(
    private val repository: PodcastRepository,
) : ViewModel() {

    val podcasts: StateFlow<List<Podcast>?> = repository.observePodcasts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _isAdding = MutableStateFlow(false)
    val isAdding: StateFlow<Boolean> = _isAdding.asStateFlow()

    private val messageChannel = Channel<PodcastMessage>(Channel.BUFFERED)
    val messages: Flow<PodcastMessage> = messageChannel.receiveAsFlow()

    private val openChannel = Channel<Long>(Channel.BUFFERED)
    /** Podcast to open after it was added by link. */
    val openPodcast: Flow<Long> = openChannel.receiveAsFlow()

    fun refreshAll() {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            try {
                val summary = repository.refreshAll()
                if (summary.failed > 0) messageChannel.send(PodcastMessage.Refreshed(summary))
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    fun addByLink(link: String) {
        if (_isAdding.value) return
        viewModelScope.launch {
            _isAdding.value = true
            try {
                when (val result = repository.subscribe(link)) {
                    is SubscribeResult.Subscribed -> openChannel.send(result.podcastId)
                    is SubscribeResult.AlreadySubscribed -> {
                        messageChannel.send(PodcastMessage.AlreadySubscribed)
                        openChannel.send(result.podcastId)
                    }
                    is SubscribeResult.Failed -> messageChannel.send(PodcastMessage.Feed(result.error, result.httpCode))
                }
            } finally {
                _isAdding.value = false
            }
        }
    }
}

data class PodcastSearchUiState(
    val query: String = "",
    val isLoading: Boolean = false,
    val results: List<PodcastSearchResult>? = null,
    val failed: Boolean = false,
    /** Feed URL currently being subscribed. */
    val subscribingFeedUrl: String? = null,
)

@HiltViewModel
class PodcastSearchViewModel @Inject constructor(
    private val search: PodcastSearch,
    private val repository: PodcastRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(PodcastSearchUiState())
    val state: StateFlow<PodcastSearchUiState> = _state.asStateFlow()

    /** Feed URL -> podcast id of everything already followed. */
    val subscribed: StateFlow<Map<String, Long>> = repository.observePodcasts()
        .map { list -> list.associate { it.feedUrl to it.id } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val messageChannel = Channel<PodcastMessage>(Channel.BUFFERED)
    val messages: Flow<PodcastMessage> = messageChannel.receiveAsFlow()

    private val openChannel = Channel<Long>(Channel.BUFFERED)
    val openPodcast: Flow<Long> = openChannel.receiveAsFlow()

    private var searchJob: Job? = null

    fun onQueryChange(query: String) = _state.update { it.copy(query = query) }

    fun search() {
        val term = _state.value.query.trim()
        if (term.isEmpty()) return
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _state.update { it.copy(isLoading = true, failed = false) }
            try {
                val results = search.search(term)
                _state.update { it.copy(isLoading = false, results = results) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(isLoading = false, failed = true) }
                messageChannel.send(PodcastMessage.SearchFailed)
            }
        }
    }

    fun subscribe(result: PodcastSearchResult) {
        subscribed.value[result.feedUrl]?.let { id ->
            viewModelScope.launch { openChannel.send(id) }
            return
        }
        if (_state.value.subscribingFeedUrl != null) return
        viewModelScope.launch {
            _state.update { it.copy(subscribingFeedUrl = result.feedUrl) }
            try {
                when (val outcome = repository.subscribe(result.feedUrl)) {
                    is SubscribeResult.Subscribed -> openChannel.send(outcome.podcastId)
                    is SubscribeResult.AlreadySubscribed -> openChannel.send(outcome.podcastId)
                    is SubscribeResult.Failed -> messageChannel.send(PodcastMessage.Feed(outcome.error, outcome.httpCode))
                }
            } finally {
                _state.update { it.copy(subscribingFeedUrl = null) }
            }
        }
    }
}

@HiltViewModel
class PodcastDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: PodcastRepository,
    private val player: PodcastPlayer,
) : ViewModel() {

    val podcastId: Long = checkNotNull(savedStateHandle.get<Long>(PODCAST_ID_ARG))

    val podcast: StateFlow<Podcast?> = repository.observePodcast(podcastId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val episodes: StateFlow<List<Episode>?> = repository.observeEpisodes(podcastId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val messageChannel = Channel<PodcastMessage>(Channel.BUFFERED)
    val messages: Flow<PodcastMessage> = messageChannel.receiveAsFlow()

    fun refresh() {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            try {
                repository.refresh(podcastId)?.let { messageChannel.send(PodcastMessage.Feed(it)) }
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    fun setPlayed(episodeId: Long, played: Boolean) {
        viewModelScope.launch { repository.setPlayed(episodeId, played) }
    }

    fun unsubscribe(onDone: () -> Unit) {
        viewModelScope.launch {
            player.onPodcastRemoved(podcastId)
            repository.unsubscribe(podcastId)
            onDone()
        }
    }
}
