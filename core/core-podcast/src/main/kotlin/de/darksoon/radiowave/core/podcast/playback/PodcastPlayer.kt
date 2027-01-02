// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.playback

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.PowerManager
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.data.crash.CrashRecorder
import de.darksoon.radiowave.core.data.crash.CrashStep
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.player.PlayerController
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.coordination.PlaybackSource
import de.darksoon.radiowave.core.podcast.data.EpisodeQueue
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.di.PodcastModule
import de.darksoon.radiowave.core.podcast.download.DownloadFiles
import de.darksoon.radiowave.core.podcast.download.EpisodeInUse
import de.darksoon.radiowave.core.podcast.download.EpisodeSource
import de.darksoon.radiowave.core.podcast.model.Episode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

enum class PodcastPlaybackError { MOBILE_DATA_BLOCKED, SOURCE, UNKNOWN }

/** What the podcast UI shows. Positions are refreshed about once per second while playing. */
data class PodcastPlaybackState(
    val episode: Episode? = null,
    val podcastTitle: String? = null,
    val artworkUrl: String? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long? = null,
    val speed: Float = 1f,
    val error: PodcastPlaybackError? = null,
    /** The loaded episode played to its end (until another episode is loaded or it restarts). */
    val ended: Boolean = false,
)

/**
 * Slim on-demand player for podcast episodes — deliberately separate from the live-radio
 * PlayerControllerImpl (no reconnect, failover, buffer watchdog or ICY handling; an episode
 * is a finite file that ExoPlayer can retry and seek on its own).
 *
 * Owns one ExoPlayer on the main thread. [PodcastPlaybackService] wraps it in a Media3
 * MediaSession for the notification, lock screen and headset buttons.
 *
 * - Progress is saved every 10 s while playing, on every pause/stop and when switching episodes.
 * - Starting an episode pauses the radio; the radio starting pauses this player
 *   ([PlaybackCoordinator]). Both also hold audio focus, which is the backstop.
 * - The "Wi-Fi only" setting of the app applies to podcast playback as well.
 * - After an episode has played to its end the next one of "Up next" ([EpisodeQueue]) starts on
 *   the same player, so the media session, its notification and Android Auto stay as they are.
 *   Whatever pauses the podcast (user, radio start, sleep timer, car left) stops that as well.
 */
@Singleton
@OptIn(UnstableApi::class)
class PodcastPlayer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: PodcastRepository,
    @Named("podcast") private val httpClient: OkHttpClient,
    private val coordinator: PlaybackCoordinator,
    private val playerController: PlayerController,
    private val settingsRepository: SettingsRepository,
    private val downloadFiles: DownloadFiles,
    private val inUse: EpisodeInUse,
    private val queue: EpisodeQueue,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private val _state = MutableStateFlow(PodcastPlaybackState())
    val state: StateFlow<PodcastPlaybackState> = _state.asStateFlow()

    private var exoPlayer: Player? = null

    /** Replaceable in tests. */
    internal var createPlayer: () -> Player = ::createExoPlayer

    // One start at a time: a tap during the change to the next episode comes after it, and wins.
    private val startMutex = Mutex()
    private var progressJob: Job? = null
    private val writeMutex = Mutex()

    // "Allow mobile data" (Wi-Fi only when false), kept current like in the radio player.
    @Volatile private var allowMobileData =
        runCatching { settingsRepository.initialSnapshotBlocking().allowMobileData }.getOrDefault(true)
    private val connectivityManager by lazy { context.getSystemService(ConnectivityManager::class.java) }
    private var networkCallbackRegistered = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            scope.launch { enforceMobileDataPolicy() }
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            scope.launch { enforceMobileDataPolicy() }
        }
    }

    init {
        coordinator.registerPauser(PlaybackSource.PODCAST) { pause() }
        _state.update { it.copy(speed = savedSpeed()) }
        scope.launch {
            settingsRepository.data
                .map { it.allowMobileData }
                .distinctUntilChanged()
                .collect { allowed ->
                    allowMobileData = allowed
                    // Turning the setting off while an episode plays on mobile data stops it.
                    enforceMobileDataPolicy()
                }
        }
    }

    /** The player for the media session; created on first use. Main thread only. */
    fun sessionPlayer(): Player = ensurePlayer()

    private val _hostedExternally = MutableStateFlow(false)

    /**
     * True while the app's main media session (RadioWaveAutoService: Android Auto, resume with
     * a media button) shows this player instead of [PodcastPlaybackService]. Android Auto only
     * connects to that service, so an episode started from the car — or resumed by a headset
     * key after the process was gone — must play in its session. Meanwhile
     * [PodcastPlaybackService] is not started and hands its session over if it runs.
     */
    val hostedExternally: StateFlow<Boolean> = _hostedExternally.asStateFlow()

    /** The main session now shows [sessionPlayer]. Main thread only. */
    fun attachToExternalSession() {
        _hostedExternally.value = true
    }

    /**
     * The main session shows the radio again (or goes away). An idle player is released, as
     * when [PodcastPlaybackService] ends; one that still plays moves back to that service.
     */
    fun detachFromExternalSession() {
        if (!_hostedExternally.value) return
        _hostedExternally.value = false
        val player = exoPlayer ?: return
        if (player.playWhenReady) {
            startPodcastService()
        } else {
            releasePlayer()
        }
    }

    /** Plays [episodeId] from its saved position, or resumes it when it is already loaded. */
    fun play(episodeId: Long) {
        scope.launch { startMutex.withLock { start(episodeId) } }
    }

    /** Plays the first episode of "Up next" now; the current one keeps its position. */
    fun playNextInQueue() {
        scope.launch {
            startMutex.withLock { queue.firstId()?.let { start(it) } }
        }
    }

    private suspend fun start(episodeId: Long) {
        val player = ensurePlayer()
        // Before looking for its file: from here on the cleanup leaves this episode alone.
        inUse.claim(episodeId)
        val loadedUri = player.currentMediaItem?.localConfiguration?.uri?.toString()
        // The downloaded file of the loaded episode was deleted meanwhile: reload (stream).
        val loadedFileGone = EpisodeSource.isLocalUri(loadedUri) && !EpisodeSource.localFileExists(loadedUri)
        val alreadyLoaded = player.currentMediaItem?.mediaId == episodeId.toString() && !loadedFileGone
        // A downloaded episode needs no network, so the Wi-Fi-only rule doesn't apply.
        val playsLocally = if (alreadyLoaded) EpisodeSource.isLocalUri(loadedUri) else isDownloaded(episodeId)
        if (!playsLocally && isBlockedByMobileDataPolicy()) {
            showBlocked(episodeId)
            return
        }
        // Resume only when exactly this episode is loaded in the player.
        if (alreadyLoaded) {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            startPlayback(player)
            return
        }
        val prepared = loadEpisode(episodeId) ?: return
        player.setMediaItem(prepared.item, prepared.startPositionMs)
        player.prepare()
        startPlayback(player)
    }

    private suspend fun isDownloaded(episodeId: Long): Boolean =
        repository.getEpisode(episodeId)?.let { EpisodeSource.select(it, downloadFiles).isLocal } == true

    /** "Wi-Fi only" and no Wi-Fi: shows the episode with the reason instead of silently doing nothing. */
    private suspend fun showBlocked(episodeId: Long) {
        val current = _state.value.episode
        val episode = if (current?.id == episodeId) current else repository.getEpisode(episodeId)
        val podcast = episode?.let { repository.getPodcast(it.podcastId) }
        pause()
        markLoadedInUse()
        _state.update {
            if (episode == null || current?.id == episodeId) {
                it.copy(error = PodcastPlaybackError.MOBILE_DATA_BLOCKED)
            } else {
                it.copy(
                    episode = episode,
                    podcastTitle = podcast?.title,
                    artworkUrl = episode.artworkUrl ?: podcast?.artworkUrl,
                    positionMs = episode.positionMs,
                    durationMs = episode.durationMs,
                    isPlaying = false,
                    isBuffering = false,
                    error = PodcastPlaybackError.MOBILE_DATA_BLOCKED,
                )
            }
        }
    }

    /**
     * [finishedId] played to its end on [player]: goes on with "Up next". Returns false when
     * playback ends here (nothing next, switched off, or paused meanwhile, e.g. by the sleep timer).
     */
    private suspend fun continueWithQueue(player: Player, finishedId: Long): Boolean = startMutex.withLock {
        fun isStillLoaded() = exoPlayer === player && player.currentMediaItem?.mediaId == finishedId.toString()
        // Another episode was started, or the player was freed: that decided what happens now.
        if (!isStillLoaded() || player.playbackState != Player.STATE_ENDED) return@withLock true
        if (!queue.autoContinue.value || !player.playWhenReady) return@withLock false
        val nextId = queue.firstId() ?: return@withLock false
        val blocked = !isDownloaded(nextId) && isBlockedByMobileDataPolicy()
        val next = loadEpisode(nextId) ?: return@withLock false
        if (!isStillLoaded()) {
            _state.update { it.copy(isBuffering = false) }
            return@withLock true
        }
        if (blocked) {
            // There, but not loading anything: a play key later tries this one, not the old one.
            player.pause()
            player.stop()
            player.setMediaItem(next.item, next.startPositionMs)
            _state.update { it.copy(isBuffering = false, error = PodcastPlaybackError.MOBILE_DATA_BLOCKED) }
            return@withLock true
        }
        CrashRecorder.step(CrashStep.PODCAST_PLAY)
        // No play(): paused in this very moment, the next episode is there but stays paused.
        player.setMediaItem(next.item, next.startPositionMs)
        player.prepare()
        true
    }

    // The player lets go of its own wake lock at the end of an episode. Without one the phone may
    // fall asleep before the next episode is loaded.
    private val nextEpisodeWakeLock by lazy {
        context.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RadioWave:nextEpisode")
            ?.apply { setReferenceCounted(false) }
    }

    private fun onEpisodeEnded(player: Player, episodeId: Long) {
        val mayContinue = queue.autoContinue.value && player.playWhenReady
        if (mayContinue) runCatching { nextEpisodeWakeLock?.acquire(NEXT_EPISODE_WAKE_LOCK_MS) }
        // Loading until it is clear whether another one follows: nothing else may start meanwhile.
        _state.update { it.copy(isPlaying = false, isBuffering = mayContinue) }
        scope.launch {
            try {
                safeWrite { repository.setPlayed(episodeId, true) }
                val goesOn = try {
                    continueWithQueue(player, episodeId)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(LOG_TAG, "Could not go on with the next episode", e)
                    false
                }
                if (!goesOn) {
                    // Played to its end: the cleanup may delete its file ("delete after listening").
                    inUse.release(episodeId)
                    _state.update { it.copy(isPlaying = false, isBuffering = false, positionMs = 0L, ended = true) }
                }
            } finally {
                runCatching { nextEpisodeWakeLock?.release() }
            }
        }
    }

    /** An episode as it goes onto the player: local file or stream, and where to start. */
    data class PreparedEpisode(val item: MediaItem, val startPositionMs: Long)

    /**
     * Reads [episodeId], publishes it as the current episode and builds its media item
     * (local file if downloaded, else the stream) with the resume position. Does not touch
     * the player — the caller (this class or the Android Auto session) sets the item.
     */
    suspend fun loadEpisode(episodeId: Long): PreparedEpisode? {
        saveProgress()
        inUse.claim(episodeId)
        val episode = repository.getEpisode(episodeId)
        if (episode == null) {
            markLoadedInUse()
            return null
        }
        val podcast = repository.getPodcast(episode.podcastId)
        val artwork = episode.artworkUrl ?: podcast?.artworkUrl
        val startMs = if (episode.played) 0L else (episode.positionMs - RESUME_REWIND_MS).coerceAtLeast(0L)
        val source = EpisodeSource.select(episode, downloadFiles)
        _state.update {
            it.copy(
                episode = episode,
                podcastTitle = podcast?.title,
                artworkUrl = artwork,
                positionMs = startMs,
                durationMs = episode.durationMs,
                isBuffering = true,
                error = null,
                ended = false,
            )
        }
        rememberLastEpisode(episode.id)
        // Its turn has come, or the user picked it: either way it is no longer up next.
        safeWrite { queue.remove(episode.id) }
        val item = MediaItem.Builder()
            .setMediaId(episode.id.toString())
            .setUri(source.uri)
            .apply {
                if (!source.isLocal && episode.mimeType == HLS_MIME) {
                    setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8)
                }
            }
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(episode.title)
                    .setArtist(podcast?.title)
                    .setAlbumTitle(podcast?.title)
                    .setArtworkUri(artwork?.let(Uri::parse))
                    .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .build(),
            )
            .build()
        return PreparedEpisode(item, startMs)
    }

    /** Back to the episode that is still loaded, after another one could not be started. */
    private fun markLoadedInUse() {
        exoPlayer?.currentMediaItem?.mediaId?.toLongOrNull()?.let(inUse::mark)
    }

    /**
     * [episodeId] as it is loaded in the player right now (item and current position), or null
     * when another episode, nothing, a finished episode or a vanished download is loaded.
     */
    fun loadedEpisode(episodeId: Long): PreparedEpisode? {
        val player = exoPlayer ?: return null
        val item = player.currentMediaItem?.takeIf { it.mediaId == episodeId.toString() } ?: return null
        if (player.playbackState == Player.STATE_ENDED) return null
        val uri = item.localConfiguration?.uri?.toString()
        if (EpisodeSource.isLocalUri(uri) && !EpisodeSource.localFileExists(uri)) return null
        return PreparedEpisode(item, player.currentPosition)
    }

    /** Episode last loaded into the player (for "resume with media buttons"), or null. */
    fun lastEpisodeId(): Long? = prefs.getLong(KEY_LAST_EPISODE, 0L).takeIf { it > 0L }

    /** The episode [lastEpisodeId] points to, if it still exists. */
    suspend fun lastEpisode(): Episode? = lastEpisodeId()?.let { repository.getEpisode(it) }

    /** Episodes started but not finished, most recent first (Android Auto "Continue listening"). */
    suspend fun inProgressEpisodes(limit: Int): List<Episode> = repository.getInProgressEpisodes(limit)

    private fun rememberLastEpisode(episodeId: Long) {
        prefs.edit { putLong(KEY_LAST_EPISODE, episodeId) }
    }

    private fun startPlayback(player: Player) {
        CrashRecorder.step(CrashStep.PODCAST_PLAY)
        _state.update { it.copy(error = null, ended = false) }
        player.playWhenReady = true
        player.play()
        // The main session already shows this player: no second session/notification.
        if (!_hostedExternally.value) startPodcastService()
    }

    private fun startPodcastService() {
        // The service owns the media session + notification; app is in the foreground here.
        CrashRecorder.step(CrashStep.ASK_PODCAST_SERVICE)
        runCatching { context.startService(Intent(context, PodcastPlaybackService::class.java)) }
            .onFailure { Log.w(LOG_TAG, "Could not start podcast service", it) }
    }

    fun togglePlayPause() {
        val player = exoPlayer
        val episode = _state.value.episode ?: return
        // After an error the player is idle with playWhenReady still set: that tap means retry.
        val active = player != null && player.playWhenReady &&
            player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE
        if (active) {
            pause()
        } else {
            play(episode.id)
        }
    }

    fun pause() {
        val player = exoPlayer ?: return
        if (!player.playWhenReady && !player.isPlaying) return
        CrashRecorder.step(CrashStep.PODCAST_PAUSE)
        player.pause()
        saveProgress()
    }

    /**
     * The player, but only while the episode shown is the one loaded in it. An episode refused
     * by the Wi-Fi-only rule is shown while the one before it stays loaded: seeking must not
     * move that one.
     */
    private fun playerOfShownEpisode(): Player? = exoPlayer?.takeIf(::isShownEpisodeLoaded)

    private fun isShownEpisodeLoaded(player: Player): Boolean {
        val shownId = _state.value.episode?.id ?: return false
        return player.currentMediaItem?.mediaId == shownId.toString()
    }

    fun seekTo(positionMs: Long) {
        val player = playerOfShownEpisode() ?: return
        player.seekTo(positionMs.coerceAtLeast(0L))
        _state.update { it.copy(positionMs = player.currentPosition) }
        saveProgress()
    }

    /**
     * Another device got further in an episode: a paused player follows, or it would store its old
     * position again. One that plays goes on, what is heard here is newer.
     */
    internal fun onProgressSynced(episodeId: Long, positionMs: Long) {
        val player = exoPlayer ?: return
        if (player.playWhenReady || player.currentMediaItem?.mediaId != episodeId.toString()) return
        player.seekTo(positionMs)
        if (isShownEpisodeLoaded(player)) _state.update { it.copy(positionMs = positionMs) }
    }

    fun skipBack() = playerOfShownEpisode()?.let { it.seekBack(); _state.update { s -> s.copy(positionMs = it.currentPosition) } }

    fun skipForward() = playerOfShownEpisode()?.let { it.seekForward(); _state.update { s -> s.copy(positionMs = it.currentPosition) } }

    fun setSpeed(speed: Float) {
        val value = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        prefs.edit { putFloat(KEY_SPEED, value) }
        exoPlayer?.setPlaybackSpeed(value)
        _state.update { it.copy(speed = value) }
    }

    /** Marks the loaded episode played and stops it (e.g. "Mark as played" in the player). */
    fun markCurrentPlayedAndStop() {
        val episode = _state.value.episode ?: return
        stopProgressUpdates()
        exoPlayer?.let { player ->
            player.pause()
            // Unloaded, so the pause can't store a position over "played".
            player.clearMediaItems()
        }
        inUse.release(episode.id)
        scope.launch { safeWrite { repository.setPlayed(episode.id, true) } }
        _state.update { it.copy(isPlaying = false, isBuffering = false, positionMs = 0L) }
    }

    /** The podcast was unfollowed: stop its episode if it is the loaded one. */
    fun onPodcastRemoved(podcastId: Long) {
        val episode = _state.value.episode?.takeIf { it.podcastId == podcastId } ?: return
        stopProgressUpdates()
        exoPlayer?.let { player ->
            player.pause()
            player.clearMediaItems()
        }
        inUse.release(episode.id)
        _state.update { PodcastPlaybackState(speed = it.speed) }
    }

    /** Progress writes must never crash playback (e.g. the episode was just deleted). */
    private suspend fun safeWrite(block: suspend () -> Unit) {
        try {
            // Serialized in launch order, so "played" is never overwritten by an older position.
            writeMutex.withLock { block() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Could not store podcast progress", e)
        }
    }

    /** Called by the service when it is destroyed: save, free the decoder and the connection. */
    internal fun onServiceDestroyed() {
        saveProgress()
        // Handed over to the main session: the player lives on there.
        if (_hostedExternally.value) return
        releasePlayer()
    }

    private fun releasePlayer() {
        saveProgress()
        stopProgressUpdates()
        unregisterNetworkCallback()
        exoPlayer?.let { player ->
            player.release()
        }
        exoPlayer = null
        CrashRecorder.setPlaying(CrashRecorder.PODCAST, false)
        _state.update { it.copy(isPlaying = false, isBuffering = false) }
    }

    fun saveProgress() {
        val player = exoPlayer ?: return
        // The id of what is actually loaded, not of what the UI shows.
        val episodeId = player.currentMediaItem?.mediaId?.toLongOrNull() ?: return
        if (player.playbackState == Player.STATE_ENDED) return
        val position = player.currentPosition
        val knownDuration = _state.value.episode?.takeIf { it.id == episodeId }?.durationMs
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: knownDuration
        scope.launch {
            withContext(NonCancellable) {
                safeWrite { repository.savePosition(episodeId, position, duration) }
            }
        }
    }

    private fun ensurePlayer(): Player {
        exoPlayer?.let { return it }
        val player = createPlayer()
        player.setPlaybackSpeed(_state.value.speed)
        player.addListener(playerListener)
        exoPlayer = player
        return player
    }

    private fun createExoPlayer(): Player {
        val dataSourceFactory = DefaultDataSource.Factory(
            context,
            OkHttpDataSource.Factory(httpClient).setUserAgent(PodcastModule.USER_AGENT),
        )
        return ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                    .build(),
                // ExoPlayer handles focus itself: the radio requesting focus pauses us.
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(SEEK_BACK_MS)
            .setSeekForwardIncrementMs(SEEK_FORWARD_MS)
            .build()
    }

    private val playerListener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) {
                // Also covers play from the notification, lock screen or a headset button,
                // which never pass through play(): the Wi-Fi-only rule is enforced here.
                if (enforceMobileDataPolicy()) return
                coordinator.onPlaybackStarting(PlaybackSource.PODCAST)
                pauseRadioIfActive()
                registerNetworkCallback()
            } else {
                unregisterNetworkCallback()
                // Paused before the end (user, focus loss, "played", Wi-Fi rule): a sleep
                // timer "until the end of the episode" no longer applies.
                if (exoPlayer?.playbackState != Player.STATE_ENDED) coordinator.onEpisodePaused()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            CrashRecorder.setPlaying(CrashRecorder.PODCAST, isPlaying)
            _state.update { it.copy(isPlaying = isPlaying) }
            // Also replayed after its end by a media button, which never passes through play().
            if (isPlaying) markLoadedInUse()
            if (isPlaying) startProgressUpdates() else {
                stopProgressUpdates()
                refreshPosition()
                saveProgress()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = exoPlayer ?: return
            val loadedDurationMs = player.duration.takeIf { d -> d != C.TIME_UNSET && d > 0 && isShownEpisodeLoaded(player) }
            _state.update {
                it.copy(
                    isBuffering = playbackState == Player.STATE_BUFFERING,
                    durationMs = loadedDurationMs ?: it.durationMs,
                    // Played again after the end (seek back, play): no longer ended.
                    ended = it.ended && playbackState == Player.STATE_ENDED,
                )
            }
            if (playbackState == Player.STATE_ENDED) {
                // Sleep timer "until the end of the episode": it pauses this player right here,
                // so "Up next" does not go on, and the timer ends.
                coordinator.onEpisodeEnded()
                val episodeId = player.currentMediaItem?.mediaId?.toLongOrNull() ?: return
                onEpisodeEnded(player, episodeId)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            CrashRecorder.step(CrashStep.PODCAST_ERROR)
            Log.w(LOG_TAG, "Podcast playback error ${error.errorCodeName}", error)
            // The finished episode's file was cleaned up and a media button plays it again.
            val item = exoPlayer?.currentMediaItem
            val uri = item?.localConfiguration?.uri?.toString()
            if (EpisodeSource.isLocalUri(uri) && !EpisodeSource.localFileExists(uri)) {
                item?.mediaId?.toLongOrNull()?.let { play(it) }
                return
            }
            val kind = when (error.errorCode) {
                in 2000..2999 -> PodcastPlaybackError.SOURCE // IO errors
                in 3000..3999 -> PodcastPlaybackError.SOURCE // parsing errors
                else -> PodcastPlaybackError.UNKNOWN
            }
            _state.update { it.copy(error = kind, isPlaying = false, isBuffering = false) }
        }
    }

    private fun pauseRadioIfActive() {
        val radio = playerController.playerState.value
        if (radio.isPlaying || radio.isLoading || radio.isBuffering) {
            playerController.pauseForExternalPlayback()
        }
    }

    private fun startProgressUpdates() {
        if (progressJob?.isActive == true) return
        progressJob = scope.launch {
            var ticks = 0
            while (isActive) {
                delay(TICK_MS)
                refreshPosition()
                if (++ticks % SAVE_EVERY_TICKS == 0) saveProgress()
            }
        }
    }

    private fun stopProgressUpdates() {
        progressJob?.cancel()
        progressJob = null
    }

    private fun refreshPosition() {
        val player = playerOfShownEpisode() ?: return
        _state.update { it.copy(positionMs = player.currentPosition) }
    }

    private fun isBlockedByMobileDataPolicy(): Boolean {
        if (allowMobileData) return false
        val manager = connectivityManager ?: return false
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork ?: return false) ?: return false
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return false
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return false
        return true
    }

    /**
     * Pauses a playing/starting episode when only mobile data is available and it isn't
     * allowed. Returns true when it blocked playback.
     */
    private fun enforceMobileDataPolicy(): Boolean {
        val player = exoPlayer ?: return false
        // The loaded episode is a downloaded file: no network involved.
        if (isLocalItemLoaded(player)) return false
        if (!player.playWhenReady || !isBlockedByMobileDataPolicy()) return false
        player.pause()
        saveProgress()
        _state.update { it.copy(isPlaying = false, isBuffering = false, error = PodcastPlaybackError.MOBILE_DATA_BLOCKED) }
        return true
    }

    private fun isLocalItemLoaded(player: Player): Boolean =
        EpisodeSource.isLocalUri(player.currentMediaItem?.localConfiguration?.uri?.toString())

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        val manager = connectivityManager ?: return
        networkCallbackRegistered = runCatching { manager.registerDefaultNetworkCallback(networkCallback) }.isSuccess
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return
        runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
        networkCallbackRegistered = false
    }

    private fun savedSpeed(): Float = prefs.getFloat(KEY_SPEED, 1f).coerceIn(MIN_SPEED, MAX_SPEED)

    companion object {
        private const val LOG_TAG = "PodcastPlayer"
        private const val PREFS_NAME = "podcast_player"
        private const val KEY_SPEED = "speed"
        private const val KEY_LAST_EPISODE = "last_episode_id"
        private const val HLS_MIME = "application/x-mpegURL"
        const val MIN_SPEED = 0.8f
        const val MAX_SPEED = 2.0f
        const val SEEK_BACK_MS = 15_000L
        const val SEEK_FORWARD_MS = 30_000L
        private const val RESUME_REWIND_MS = 3_000L
        private const val TICK_MS = 1_000L
        private const val SAVE_EVERY_TICKS = 10
        private const val NEXT_EPISODE_WAKE_LOCK_MS = 30_000L
        val SPEEDS = listOf(0.8f, 1.0f, 1.2f, 1.5f, 1.75f, 2.0f)
    }
}
