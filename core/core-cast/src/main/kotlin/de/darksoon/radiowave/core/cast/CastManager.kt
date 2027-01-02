// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.cast

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.images.WebImage
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.RadioPlayerManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@Singleton
class CastManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val radioPlayerManager: RadioPlayerManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var castContext: CastContext? = null
    private var didRegisterListener = false
    private var didStartObservingPlayerState = false
    private val loadTracker = CastLoadTracker()
    private var attachedRemoteMediaClient: RemoteMediaClient? = null
    // Paused by the user on the receiver: a connection that comes back must not start it.
    private var isRemotePaused = false
    private val _isCasting = MutableStateFlow(false)
    /**
     * True while a Cast session is connected and the receiver accepted the current station.
     * Goes false again after a failed load so the in-app controls drive the local player,
     * which keeps playing in that case.
     */
    val isCasting: StateFlow<Boolean> = _isCasting.asStateFlow()
    private val _loadFailures = MutableSharedFlow<Station>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    /** One event per station the receiver refused to load; playback stayed on the phone. */
    val loadFailures: SharedFlow<Station> = _loadFailures.asSharedFlow()
    private val _isRemotePlaying = MutableStateFlow(false)
    val isRemotePlaying: StateFlow<Boolean> = _isRemotePlaying.asStateFlow()

    private val remoteMediaClientCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            updateRemotePlaybackState(attachedRemoteMediaClient)
        }
    }

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) = Unit

        override fun onSessionStarted(session: CastSession, sessionId: String) {
            loadTracker.reset()
            isRemotePaused = false
            attachRemoteMediaClient(session.remoteMediaClient)
            loadCurrentStationIntoSession(session)
        }

        override fun onSessionStartFailed(session: CastSession, error: Int) = Unit

        override fun onSessionResuming(session: CastSession, sessionId: String) = Unit

        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            if (radioPlayerManager.isAlarmActive) {
                // An old session comes back while the alarm rings: stay on the phone.
                endSessionForAlarm()
                return
            }
            loadTracker.reset()
            // Updates isRemotePaused if the television already reports what it does now.
            attachRemoteMediaClient(session.remoteMediaClient)
            loadCurrentStationIntoSession(
                session,
                autoplay = !isRemotePaused ||
                    radioPlayerManager.playerState.value.let { it.isPlaying || it.isLoading || it.isBuffering },
            )
        }

        override fun onSessionResumeFailed(session: CastSession, error: Int) = Unit

        override fun onSessionSuspended(session: CastSession, reason: Int) {
            detachRemoteMediaClient()
        }

        override fun onSessionEnding(session: CastSession) = Unit

        override fun onSessionEnded(session: CastSession, error: Int) {
            loadTracker.reset()
            loadTracker.forgetLocalPause()
            isRemotePaused = false
            detachRemoteMediaClient()
        }
    }

    /** Widget, tile and shortcuts reach the receiver through this. */
    private val remoteOutput = object : RadioPlayerManager.RemoteOutput {
        override fun resume(station: Station): Boolean {
            val client = attachedRemoteMediaClient ?: return false
            // The app was swiped away while the television went on: here nothing is shown any
            // more, so going on only there would look like a dead tap.
            val isShown = radioPlayerManager.playerState.value.currentStation?.uuid == station.uuid
            if (!isShown || !loadTracker.isLoaded(station.uuid) || hasStopped(client)) {
                // Stopped here or on the television itself: starting it here loads it there again.
                loadTracker.forgetLoaded()
                publishRemotePlaying()
                return false
            }
            if (!_isRemotePlaying.value) client.play()
            return true
        }

        override fun togglePlayback() = this@CastManager.togglePlayback()
    }

    fun initialize() {
        val sharedCastContext = runCatching {
            CastContext.getSharedInstance(context)
        }.getOrNull() ?: return

        castContext = sharedCastContext
        radioPlayerManager.setExternalSessionEnder(::endSessionForAlarm)
        radioPlayerManager.setRemoteOutput(remoteOutput)
        attachRemoteMediaClient(sharedCastContext.sessionManager.currentCastSession?.remoteMediaClient)
        if (!didRegisterListener) {
            sharedCastContext.sessionManager.addSessionManagerListener(
                sessionListener,
                CastSession::class.java,
            )
            didRegisterListener = true
        }
        if (!didStartObservingPlayerState) {
            observePlayerState()
            didStartObservingPlayerState = true
        }
    }

    /**
     * Tear down the Cast integration: cancels the observer coroutine scope,
     * removes the session listener from Google Play Services, and detaches
     * the remote media client. Idempotent — safe to call multiple times.
     *
     * Intended for app shutdown / Process lifecycle ON_DESTROY.
     */
    fun release() {
        scope.cancel()
        radioPlayerManager.setExternalSessionEnder(null)
        radioPlayerManager.setRemoteOutput(null)
        castContext?.sessionManager?.let { sm ->
            if (didRegisterListener) {
                runCatching { sm.removeSessionManagerListener(sessionListener, CastSession::class.java) }
                didRegisterListener = false
            }
        }
        detachRemoteMediaClient()
        didStartObservingPlayerState = false
    }

    private fun observePlayerState() {
        scope.launch {
            radioPlayerManager.playerState.collectLatest { playerState ->
                publishRemotePlaying()
                if (playerState.isPlaying) loadTracker.forgetLocalPause()
                val session = castContext?.sessionManager?.currentCastSession ?: return@collectLatest
                loadStationIntoSessionIfNeeded(session, playerState)
            }
        }
    }

    private fun loadCurrentStationIntoSession(session: CastSession, autoplay: Boolean = true) {
        // Also during an alarm: connecting now is the user's own choice.
        loadStationIntoSessionIfNeeded(
            session,
            radioPlayerManager.playerState.value,
            force = true,
            alarmActive = false,
            autoplay = autoplay,
        )
    }

    private fun loadStationIntoSessionIfNeeded(
        session: CastSession,
        playerState: PlayerState,
        force: Boolean = false,
        alarmActive: Boolean = radioPlayerManager.isAlarmActive,
        autoplay: Boolean = true,
    ) {
        val station = playerState.currentStation ?: return
        val shouldLoad = loadTracker.shouldLoad(
            station.uuid,
            force,
            isLocalLoading = playerState.isLoading,
            alarmActive = alarmActive,
        )
        if (!shouldLoad) return

        val remoteMediaClient = session.remoteMediaClient ?: return
        val mediaInfo = buildMediaInfo(station)
        val token = loadTracker.onLoadRequested(station.uuid)
        // Local playback keeps running until the receiver confirmed the load — pausing it
        // up front left the user in silence whenever the receiver rejected the stream
        // (unsupported codec, HTTP-only URL, receiver app crash, ...).
        val pendingResult = try {
            remoteMediaClient.load(
                MediaLoadRequestData.Builder()
                    .setMediaInfo(mediaInfo)
                    .setAutoplay(autoplay)
                    .build(),
            )
        } catch (e: RuntimeException) {
            Log.w(LOG_TAG, "Cast load request for ${station.uuid} threw", e)
            onLoadResult(remoteMediaClient, station, token, success = false)
            return
        }
        // Delivered on the main looper, like every Cast SDK callback.
        pendingResult.setResultCallback { result ->
            val success = result.status.isSuccess
            if (!success) {
                Log.w(LOG_TAG, "Cast load for ${station.uuid} failed: ${result.status}")
            }
            onLoadResult(remoteMediaClient, station, token, success)
        }
    }

    private fun onLoadResult(
        remoteMediaClient: RemoteMediaClient,
        station: Station,
        token: Long,
        success: Boolean,
    ) {
        // Session ended/switched meanwhile — the answer belongs to a client we no longer use.
        if (attachedRemoteMediaClient !== remoteMediaClient) return
        if (!loadTracker.onLoadResult(token, success)) return
        publishCastingState()
        if (success) {
            radioPlayerManager.pauseForExternalPlayback()
            loadTracker.onLocalPausedForCast()
            return
        }
        // Keep (or bring back) the phone as output: after a forced load on session resume
        // the local player may still be paused for the cast. One the user paused stays paused.
        val playerState = radioPlayerManager.playerState.value
        if (
            loadTracker.isLocalPausedForCast &&
            playerState.currentStation?.uuid == station.uuid &&
            !playerState.isPlaying &&
            !playerState.isLoading
        ) {
            loadTracker.forgetLocalPause()
            radioPlayerManager.togglePlayPause()
        }
        _loadFailures.tryEmit(station)
    }

    private fun buildMediaInfo(station: Station): MediaInfo {
        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MUSIC_TRACK).apply {
            putString(MediaMetadata.KEY_TITLE, station.name)
            station.country?.takeIf { it.isNotBlank() }?.let {
                putString(MediaMetadata.KEY_SUBTITLE, it)
            }
            // Security: faviconUrl is community-editable API data (see PlayerControllerImpl's
            // matching guard on the same field) — only hand http/https URIs to the Cast SDK.
            station.faviconUrl
                ?.takeIf { it.isNotBlank() }
                ?.let(Uri::parse)
                ?.takeIf { it.scheme?.lowercase() in setOf("http", "https") }
                ?.let(::WebImage)
                ?.let(::addImage)
        }

        return MediaInfo.Builder(station.streamUrl)
            .setStreamType(MediaInfo.STREAM_TYPE_LIVE)
            .setContentType(inferContentType(station))
            .setMetadata(metadata)
            .build()
    }

    fun isCastSessionActive(): Boolean = _isCasting.value

    fun togglePlayback() {
        val remoteMediaClient = attachedRemoteMediaClient ?: return
        if (hasStopped(remoteMediaClient)) {
            // Stopped on the television itself: nothing there to go on with, load it again.
            if (loadTracker.isLoading) return
            loadTracker.forgetLoaded()
            castContext?.sessionManager?.currentCastSession?.let { loadCurrentStationIntoSession(it) }
            return
        }
        remoteMediaClient.togglePlayback()
        updateRemotePlaybackState(remoteMediaClient)
    }

    private fun hasStopped(client: RemoteMediaClient): Boolean =
        !client.hasMediaSession() || client.playerState == MediaStatus.PLAYER_STATE_IDLE

    fun stopCasting() {
        attachedRemoteMediaClient?.stop()
        castContext?.sessionManager?.endCurrentSession(true)
        detachRemoteMediaClient()
        loadTracker.reset()
        loadTracker.forgetLocalPause()
        radioPlayerManager.stop()
    }

    /**
     * The radio alarm or connected headphones want the sound on the phone: end the session, but
     * leave the phone's radio alone.
     */
    private fun endSessionForAlarm() {
        val sessionManager = castContext?.sessionManager ?: return
        // Detached first, so a load result still on its way can't pause the phone.
        detachRemoteMediaClient()
        loadTracker.reset()
        loadTracker.forgetLocalPause()
        if (sessionManager.currentCastSession != null) sessionManager.endCurrentSession(true)
    }

    private fun attachRemoteMediaClient(remoteMediaClient: RemoteMediaClient?) {
        radioPlayerManager.setExternalPlaybackStopper(
            remoteMediaClient?.let { client ->
                {
                    client.stop()
                    loadTracker.onStopRequested()
                    publishRemotePlaying()
                }
            },
        )
        if (attachedRemoteMediaClient === remoteMediaClient) {
            updateRemotePlaybackState(remoteMediaClient)
            publishCastingState()
            return
        }
        attachedRemoteMediaClient?.unregisterCallback(remoteMediaClientCallback)
        attachedRemoteMediaClient = remoteMediaClient
        remoteMediaClient?.registerCallback(remoteMediaClientCallback)
        publishCastingState()
        updateRemotePlaybackState(remoteMediaClient)
    }

    private fun publishCastingState() {
        _isCasting.value = attachedRemoteMediaClient != null && !loadTracker.lastLoadFailed
        publishRemotePlaying()
    }

    /** Only once the receiver has the current station; until then the phone plays it. */
    private fun publishRemotePlaying() {
        val current = radioPlayerManager.playerState.value.currentStation?.uuid
        val onReceiver = attachedRemoteMediaClient != null && current != null && loadTracker.isLoaded(current)
        radioPlayerManager.setRemotePlaying(if (onReceiver) _isRemotePlaying.value else null)
    }

    private fun detachRemoteMediaClient() {
        radioPlayerManager.setExternalPlaybackStopper(null)
        attachedRemoteMediaClient?.unregisterCallback(remoteMediaClientCallback)
        attachedRemoteMediaClient = null
        _isCasting.value = false
        _isRemotePlaying.value = false
        publishRemotePlaying()
    }

    private fun updateRemotePlaybackState(remoteMediaClient: RemoteMediaClient?) {
        _isRemotePlaying.value = remoteMediaClient?.isPlaying == true || remoteMediaClient?.isBuffering == true
        if (remoteMediaClient?.hasMediaSession() == true) isRemotePaused = remoteMediaClient.isPaused
        publishRemotePlaying()
    }

    private companion object {
        const val LOG_TAG = "CastManager"
    }

    private fun inferContentType(station: Station): String {
        val codec = station.codec?.lowercase().orEmpty()
        val url = station.streamUrl.lowercase()
        return when {
            url.contains(".m3u8") -> "application/x-mpegURL"
            codec.contains("aac") || codec.contains("aac+") || codec.contains("aacp") -> "audio/aac"
            codec.contains("ogg") || codec.contains("vorbis") -> "audio/ogg"
            codec.contains("opus") -> "audio/ogg"
            codec.contains("flac") -> "audio/flac"
            else -> "audio/mpeg"
        }
    }
}
