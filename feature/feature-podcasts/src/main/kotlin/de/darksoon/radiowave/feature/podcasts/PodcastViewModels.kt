// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.darksoon.radiowave.core.player.RadioPlayerManager
import de.darksoon.radiowave.core.player.SleepTimerMode
import de.darksoon.radiowave.core.podcast.chapters.ChapterParser
import de.darksoon.radiowave.core.podcast.chapters.ChaptersLoader
import de.darksoon.radiowave.core.podcast.data.EpisodeQueue
import de.darksoon.radiowave.core.podcast.data.FeedError
import de.darksoon.radiowave.core.podcast.download.CleanupHistory
import de.darksoon.radiowave.core.podcast.download.CleanupLog
import de.darksoon.radiowave.core.podcast.download.CleanupPreview
import de.darksoon.radiowave.core.podcast.download.CleanupRules
import de.darksoon.radiowave.core.podcast.download.DownloadCleaner
import de.darksoon.radiowave.core.podcast.download.DownloadSettings
import de.darksoon.radiowave.core.podcast.download.DownloadStorage
import de.darksoon.radiowave.core.podcast.download.EnqueueResult
import de.darksoon.radiowave.core.podcast.download.PodcastDownloadManager
import de.darksoon.radiowave.core.podcast.model.Chapter
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.data.RefreshSummary
import de.darksoon.radiowave.core.podcast.data.SubscribeResult
import de.darksoon.radiowave.core.podcast.discover.DiscoverSettings
import de.darksoon.radiowave.core.podcast.discover.PodcastRecommendations
import de.darksoon.radiowave.core.podcast.discover.PodcastSignalsStore
import de.darksoon.radiowave.core.podcast.model.Episode
import de.darksoon.radiowave.core.podcast.model.Podcast
import de.darksoon.radiowave.core.podcast.model.PodcastSearchResult
import de.darksoon.radiowave.core.podcast.model.QueuedEpisode
import de.darksoon.radiowave.core.podcast.playback.PodcastPlaybackState
import de.darksoon.radiowave.core.podcast.playback.PodcastPlayer
import de.darksoon.radiowave.core.podcast.search.PodcastSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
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
    data object DownloadWaitingForWifi : PodcastMessage
    data object DownloadNotPossible : PodcastMessage
    data object AutoDownloadOn : PodcastMessage
    data object AddedFirst : PodcastMessage
    data object AddedLast : PodcastMessage
    data object QueueFull : PodcastMessage
    data object DiscoverFailed : PodcastMessage
    data object DiscoverNoFeed : PodcastMessage
}

/** Playback controls shared by the mini player and the episode player. */
@HiltViewModel
class PodcastPlaybackViewModel @Inject constructor(
    private val player: PodcastPlayer,
    private val playerManager: RadioPlayerManager,
    queue: EpisodeQueue,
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

    /** First episode of "Up next", or null. */
    val nextEpisode: StateFlow<QueuedEpisode?> = queue.episodes.map { it.firstOrNull() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    fun playNextEpisode() = player.playNextInQueue()
}

@HiltViewModel
class PodcastLibraryViewModel @Inject constructor(
    private val repository: PodcastRepository,
    private val cleanupLog: CleanupLog,
    queue: EpisodeQueue,
) : ViewModel() {

    /** Number of episodes in "Up next". */
    val queueSize: StateFlow<Int> = queue.episodeIds.map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val cleanupHistory: StateFlow<CleanupHistory> = cleanupLog.history

    fun dismissCleanupNotice() = cleanupLog.markSeen()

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
    private val signals: PodcastSignalsStore,
) : ViewModel() {

    private val _state = MutableStateFlow(PodcastSearchUiState())
    val state: StateFlow<PodcastSearchUiState> = _state.asStateFlow()

    /** Feed key (see PodcastRecommendations.feedKey) -> podcast id of everything already followed. */
    val subscribed: StateFlow<Map<String, Long>> = repository.observePodcasts()
        .map { list -> list.associate { PodcastRecommendations.feedKey(it.feedUrl) to it.id } }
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
        subscribed.value[PodcastRecommendations.feedKey(result.feedUrl)]?.let { id ->
            viewModelScope.launch { openChannel.send(id) }
            return
        }
        if (_state.value.subscribingFeedUrl != null) return
        viewModelScope.launch {
            _state.update { it.copy(subscribingFeedUrl = result.feedUrl) }
            try {
                when (val outcome = repository.subscribe(result.feedUrl)) {
                    is SubscribeResult.Subscribed -> {
                        // Apple id and genre stay on the device (hide it from charts, suggestions).
                        signals.rememberAppleEntry(outcome.podcastId, result.collectionId, result.appleGenreId)
                        openChannel.send(outcome.podcastId)
                    }
                    is SubscribeResult.AlreadySubscribed -> openChannel.send(outcome.podcastId)
                    is SubscribeResult.Failed -> messageChannel.send(PodcastMessage.Feed(outcome.error, outcome.httpCode))
                }
            } finally {
                _state.update { it.copy(subscribingFeedUrl = null) }
            }
        }
    }
}

/** Turns a download request into the snackbar it needs (if any). */
internal fun EnqueueResult.message(): PodcastMessage? = when (this) {
    is EnqueueResult.Queued -> if (waitingForWifi) PodcastMessage.DownloadWaitingForWifi else null
    EnqueueResult.NotDownloadable -> PodcastMessage.DownloadNotPossible
    EnqueueResult.AlreadyDownloaded, EnqueueResult.UnknownEpisode -> null
}

@HiltViewModel
class PodcastDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: PodcastRepository,
    private val player: PodcastPlayer,
    private val downloads: PodcastDownloadManager,
    private val queue: EpisodeQueue,
) : ViewModel() {

    /** Episodes in "Up next". */
    val queuedIds: StateFlow<Set<Long>> = queue.episodeIds.map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    fun playNext(episodeId: Long) = addToQueue(PodcastMessage.AddedFirst) { queue.addFirst(episodeId) }

    fun playLast(episodeId: Long) = addToQueue(PodcastMessage.AddedLast) { queue.addLast(episodeId) }

    fun removeFromQueue(episodeId: Long) {
        viewModelScope.launch { queue.remove(episodeId) }
    }

    private fun addToQueue(added: PodcastMessage, add: suspend () -> Boolean) {
        viewModelScope.launch { messageChannel.send(if (add()) added else PodcastMessage.QueueFull) }
    }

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

    fun download(episodeId: Long) {
        viewModelScope.launch { downloads.enqueue(episodeId).message()?.let { messageChannel.send(it) } }
    }

    /** Cancels a running download or deletes the file of a finished one. */
    fun deleteDownload(episodeId: Long) {
        viewModelScope.launch { downloads.delete(episodeId) }
    }

    fun setAutoDownload(enabled: Boolean) {
        viewModelScope.launch {
            downloads.setAutoDownload(podcastId, enabled)
            if (enabled) messageChannel.send(PodcastMessage.AutoDownloadOn)
        }
    }

    fun unsubscribe(onDone: () -> Unit) {
        viewModelScope.launch {
            player.onPodcastRemoved(podcastId)
            // Files first: the rows disappear with the podcast (cascade).
            downloads.deleteForPodcast(podcastId)
            repository.unsubscribe(podcastId)
            onDone()
        }
    }
}

data class ChaptersUiState(val loading: Boolean = false, val chapters: List<Chapter> = emptyList())

/**
 * The open episode in the full-screen player: its live download state and its chapters. The
 * Podcasting 2.0 chapters file is fetched here, i.e. only when the episode player is open.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class EpisodeExtrasViewModel @Inject constructor(
    player: PodcastPlayer,
    private val repository: PodcastRepository,
    private val chaptersLoader: ChaptersLoader,
    private val downloads: PodcastDownloadManager,
) : ViewModel() {

    private val episodeId = player.state.map { it.episode?.id }.distinctUntilChanged()

    val episode: StateFlow<Episode?> = episodeId
        .flatMapLatest { id -> if (id == null) flowOf(null) else repository.observeEpisode(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val chapters: StateFlow<ChaptersUiState> = episodeId
        .flatMapLatest { id ->
            flow {
                if (id == null) {
                    emit(ChaptersUiState())
                    return@flow
                }
                val current = repository.getEpisode(id)
                if (current == null) {
                    emit(ChaptersUiState())
                    return@flow
                }
                if (current.chapters.isNotEmpty() || current.chaptersUrl == null) {
                    emit(ChaptersUiState(chapters = ChapterParser.withinDuration(current.chapters, current.durationMs)))
                } else {
                    emit(ChaptersUiState(loading = true))
                    emit(ChaptersUiState(chapters = chaptersLoader.chaptersFor(current)))
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ChaptersUiState())

    private val messageChannel = Channel<PodcastMessage>(Channel.BUFFERED)
    val messages: Flow<PodcastMessage> = messageChannel.receiveAsFlow()

    fun download() {
        val id = episode.value?.id ?: return
        viewModelScope.launch { downloads.enqueue(id).message()?.let { messageChannel.send(it) } }
    }

    fun deleteDownload() {
        val id = episode.value?.id ?: return
        viewModelScope.launch { downloads.delete(id) }
    }
}

/** State and actions of the podcast download rows in Settings → Storage & Data. */
@HiltViewModel
class PodcastDownloadSettingsViewModel @Inject constructor(
    private val downloads: PodcastDownloadManager,
    private val discoverSettings: DiscoverSettings,
    private val downloadSettings: DownloadSettings,
    private val cleaner: DownloadCleaner,
    cleanupLog: CleanupLog,
) : ViewModel() {

    /** New rules waiting for a yes, and what they would delete right away. */
    class PendingCleanup(val rules: CleanupRules, val preview: CleanupPreview)

    val cleanupRules: StateFlow<CleanupRules> = downloadSettings.cleanupRules
    val cleanupHistory: StateFlow<CleanupHistory> = cleanupLog.history

    private val _pendingCleanup = MutableStateFlow<PendingCleanup?>(null)
    val pendingCleanup: StateFlow<PendingCleanup?> = _pendingCleanup.asStateFlow()

    fun requestCleanupRules(rules: CleanupRules) {
        viewModelScope.launch {
            val preview = cleaner.preview(rules)
            if (preview.downloads == 0) {
                downloadSettings.setCleanupRules(rules)
            } else {
                _pendingCleanup.value = PendingCleanup(rules, preview)
            }
        }
    }

    fun confirmCleanupRules() {
        _pendingCleanup.value?.let { downloadSettings.setCleanupRules(it.rules) }
        _pendingCleanup.value = null
    }

    fun dismissCleanupRules() {
        _pendingCleanup.value = null
    }

    val suggestionsEnabled: StateFlow<Boolean> = discoverSettings.suggestionsEnabled

    fun setSuggestionsEnabled(enabled: Boolean) = discoverSettings.setSuggestionsEnabled(enabled)

    val allowMobileData: StateFlow<Boolean> = downloads.allowMobileData

    val storage: StateFlow<DownloadStorage?> = downloads.observeStorage()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun setAllowMobileData(allowed: Boolean) {
        viewModelScope.launch { downloads.setAllowMobileData(allowed) }
    }

    /** [onDone] gets false when not everything could be deleted. */
    fun deleteAll(onDone: (Boolean) -> Unit) {
        viewModelScope.launch { onDone(downloads.deleteAll()) }
    }
}
