// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.PowerManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.data.crash.CrashRecorder
import de.darksoon.radiowave.core.data.crash.CrashStep
import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.model.AppSettings
import de.darksoon.radiowave.core.model.PlayerError
import de.darksoon.radiowave.core.model.PlayerNotice
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.RewindState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.StreamMetadata
import de.darksoon.radiowave.core.model.StreamTitleParser
import de.darksoon.radiowave.core.model.TitleStabilizer
import de.darksoon.radiowave.core.model.RecognizedTitlePolicy
import de.darksoon.radiowave.core.player.nowplaying.ExternalTrackSource
import de.darksoon.radiowave.core.player.nowplaying.RecognizedTitleMerger
import de.darksoon.radiowave.core.model.search.streamsOfSameStation
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.coordination.PlaybackSource
import de.darksoon.radiowave.core.player.timeshift.RewindController
import de.darksoon.radiowave.core.player.visualizer.AudioVisualizerTap
import de.darksoon.radiowave.core.player.visualizer.SilenceMeter
import de.darksoon.radiowave.core.player.visualizer.VisualizerAudioProcessor
import androidx.media3.datasource.okhttp.OkHttpDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import okhttp3.ConnectionPool
import de.darksoon.radiowave.core.player.preload.PreloadedRedirects
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

@Singleton
@UnstableApi
class PlayerControllerImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val stationRepository: StationRepository,
    private val settingsRepository: de.darksoon.radiowave.core.data.repository.SettingsRepository,
    private val coverArtRepository: de.darksoon.radiowave.core.data.repository.CoverArtRepository,
    // Spectrum tap (visualizer/AudioVisualizerTap.kt), handed to the RenderersFactory.
    private val visualizerTap: AudioVisualizerTap,
    // Pauses the podcast player when the radio starts (see requestAudioFocus).
    private val playbackCoordinator: PlaybackCoordinator,
    // Redirect targets of the neighbouring stations (opt-in "preload neighbouring stations",
    // see preload/StationPreloader). Empty unless that setting is on.
    private val preloadedRedirects: PreloadedRedirects = PreloadedRedirects(),
    // Local stream memory: start reliability per URL and the adaptive buffer per station.
    private val streamHealth: StreamHealthStore = StreamHealthStore.inMemory(),
    // Songs the phone recognized itself (opt-in Pixel "Now Playing"); used only while the
    // station sends no title of its own, see nowplaying/RecognizedTitleMerger.
    private val externalTrackSource: ExternalTrackSource = ExternalTrackSource(),
) : PlayerController {

    private var exoPlayer: ExoPlayer? = null
    private var exoPlayerListener: Player.Listener? = null
    private val equalizerController = EqualizerController()
    private var reconnectJob: Job? = null
    private var bufferingWatchdogJob: Job? = null
    // Debounced iTunes cover lookup for the current ICY song — see scheduleCoverArtFetch.
    private var coverArtFetchJob: Job? = null
    private val coverArtFetchDebounceMs = 800L
    // ICY title debounce (TitleStabilizer): a weak value (empty, slogan, station name) waiting
    // for its hold time, and the job that re-checks it when the hold ends.
    private var pendingStreamTitle: TitleStabilizer.Pending? = null
    private var streamTitleHoldJob: Job? = null
    private var playbackLostRecoveryJob: Job? = null
    private var restartGuardJob: Job? = null
    private var reconnectAttempts = 0
    private var playbackLostRecoveryAttempts = 0
    // Stream failover on playback errors: quickRetryCount — fast retries of the same stream
    // before looking for another variant; failedStreamUrls — URLs that already failed in
    // this session; isPermanentPlaybackFailure — set once an error is classified as
    // permanent: no automatic recovery path may restart the stream until the user
    // starts/resumes playback again; playbackGeneration — bumped by every user/stop/pause
    // action so a running failover lookup can tell that it is stale; streamFailoverJob —
    // the failover lookup.
    private var quickRetryCount = 0
    private val maxQuickRetries = 2
    private val failedStreamUrls = LinkedHashSet<String>()
    private val maxFailedStreamUrls = 5
    private var isPermanentPlaybackFailure = false
    // FIX 2026-11-01: whether the CURRENT stream URL reached STATE_READY in this session.
    // Container/decoder errors after that are glitches of a live stream, not a broken URL.
    private var currentStreamReachedReady = false
    private var playbackGeneration = 0L
    private var streamFailoverJob: Job? = null
    private val failoverRestartDelayMs = 250L
    private var userPausedPlayback = false
    private var isStopping = false
    // Set by release(): late callbacks (Player.Listener, controller bind) must not
    // re-register callbacks or restart the service after controllerScope.cancel().
    @Volatile private var isReleased = false
    // Tracks whether registerClick was already called for the current station session.
    private var clickRegisteredForCurrentSession = false
    private val maxReconnectAttempts = 10
    private val maxPlaybackLostRecoveryAttempts = 4
    private val initialReconnectDelayMs = 1_000L
    private val maxReconnectDelayMs = 10_000L
    private val networkRecoveryDelayMs = 250L
    private val networkRecoveryCooldownMs = 2_500L
    private val playbackLostRecoveryDelayMs = 700L
    // FIX 2026-12-14 (Funkloch): a live stream that delivers no new data for this long is
    // dead. The watchdog only fires when the buffer made no progress (see
    // startBufferingWatchdog), so a slow but working connection is never restarted.
    private val defaultBufferingStallThresholdMs = 12_000L
    private val timeshiftGuardBufferingStallThresholdMs = 20_000L
    // FIX 2026-12-14 (Funkloch): once the fast recovery paths are used up, the app no longer
    // gives up for good. It keeps trying every [networkRetryIntervalMs] for
    // [networkRetryWindowMs], and immediately when Android reports a working network again.
    private var networkRetryJob: Job? = null
    // Counted in rounds, not wall-clock time: SystemClock does not follow virtual test
    // time, and a stuck clock would turn the window into an endless loop.
    private var networkRetryRounds = 0
    private val networkRetryIntervalMs = 15_000L
    private val networkRetryWindowMs = 10 * 60_000L
    private val maxNetworkRetryRounds = (networkRetryWindowMs / networkRetryIntervalMs).toInt()
    // When waiting for the network began; 0 = not waiting. Besides the rounds, because the
    // timers freeze in deep sleep: a network that returns hours later must not start the radio.
    private var networkRetryStartedAtMs = 0L
    // The running attempt came from the slow retry: a network error goes straight back to
    // waiting instead of through ten more fast attempts.
    private var isSlowRetryAttempt = false
    // The running attempt is the first one after the network returned. On a shaky network it
    // often hangs while the next one connects at once, so it gets less time.
    private var isFirstAttemptAfterReturn = false
    // Last known VALIDATED state of the default network; a false -> true change means the
    // internet is back (cellular dead spots usually never fire onLost).
    private var defaultNetworkValidated: Boolean? = null
    // The default network seen last by onAvailable. The first onAvailable after registering
    // the callback only reports the current network and must not restart anything (Audit W1).
    private var lastDefaultNetwork: Network? = null
    // Set while restartStream itself flips playWhenReady, so the listener does not take
    // that for a user resume (Audit W2).
    private var isProgrammaticPlayWhenReady = false
    // Keeps the CPU awake while the app tries to get the stream back: without it, backoff
    // and slow-retry timers freeze in deep sleep (screen off, phone not charging; Audit W6).
    private val recoveryWakeLock: PowerManager.WakeLock? = runCatching {
        context.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RadioWave:streamRecovery")
            ?.apply { setReferenceCounted(false) }
    }.getOrNull()
    // Own OkHttp client for the streams: Happy Eyeballs (IPv4/IPv6 in parallel) instead of
    // trying addresses one after the other, and a pool that is emptied on a network change
    // so no request reuses a socket from before the dead spot (Audit "station switch").
    private val streamHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(STREAM_CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(STREAM_READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .connectionPool(ConnectionPool())
        .fastFallback(true)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        // One-shot shortcut to a preloaded redirect target; falls back to the original URL.
        .addInterceptor(preloadedRedirects)
        .build()
    private val controllerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // Digital-silence detection, fed by the audio processor (no timer, see SilenceMeter).
    // The callbacks come from the audio thread and are handed to the main thread here.
    private val silenceMeter = SilenceMeter().apply {
        val meter = this
        onSilence = { generation -> controllerScope.launch { handleStreamSilence(generation) } }
        onSoundResumed = { generation ->
            controllerScope.launch { if (generation == meter.generation) clearSilenceNotice() }
        }
    }
    // Silence recovery is tried once per playback session (start or manual resume); a second
    // silent phase only shows a notice.
    private var silenceRecoveryUsed = false
    // True once ICY/ID3/Vorbis delivered a title in this station session: titles then come
    // from there only, not from MediaMetadata echoes or HLS #EXTINF lines.
    private var streamTitleSourceSeen = false
    // Last playback state seen by the listener, to tell a rebuffer (READY → BUFFERING) from
    // a start.
    private var lastObservedPlaybackState = Player.STATE_IDLE
    // Rebuffers right after a network change or a resume are expected, not the station's
    // fault (see shouldCountRebuffer).
    private var lastNetworkChangeAtElapsedMs = 0L
    private var lastResumeAtElapsedMs = 0L

    // Since when nothing has been heard; null while playing. A second loss (the ringing call
    // is answered) or a refused play in between does not start it anew.
    private var silentSinceElapsedMs: Long? = null
    // HLS #EXTINF titles: playlist refreshes seen without ICY/ID3/Vorbis titles.
    private var hlsRefreshesWithoutTitleSource = 0
    // Low-load metadata throttle: the newest title that arrived inside the window, offered
    // again once the window ends (trailing throttle) instead of being dropped.
    private var throttledStreamTitle: String? = null
    private var throttledStreamTitleJob: Job? = null
    private var analyticsListener: AnalyticsListener? = null
    // The EQ follows the output route (off on Bluetooth): checked on device callbacks and
    // every few seconds while playing.
    private val equalizerRouteMonitor = EqualizerRouteMonitor(
        scope = controllerScope,
        intervalMs = EQUALIZER_ROUTE_CHECK_INTERVAL_MS,
        settleDelayMs = EQUALIZER_ROUTE_SETTLE_DELAY_MS,
        check = ::refreshEqualizerForOutput,
    )
    private val connectivityManager: ConnectivityManager? =
        context.getSystemService(ConnectivityManager::class.java)
    // Cached snapshot of all settings from DataStore via SettingsRepository.
    // Stream-started Eagerly so synchronous reads (.value) always have a value
    // before the first stream is started.
    private val settingsState: kotlinx.coroutines.flow.StateFlow<de.darksoon.radiowave.core.data.repository.AppSettingsState> =
        settingsRepository.data.stateIn(
            scope = controllerScope,
            started = kotlinx.coroutines.flow.SharingStarted.Eagerly,
            // Synchronous snapshot — avoids a window after construction where
            // settings reads (mobile data policy, buffer profile, thermal mode,
            // last station for auto-resume, ...) return DEFAULTS instead of the
            // user's saved values.
            initialValue = settingsRepository.initialSnapshotBlocking(),
        )
    private var isNetworkCallbackRegistered = false
    private var networkLossObserved = false
    private var lastNetworkRecoveryAt = 0L
    private var isForegroundServiceRunning = false
    private var isAutomotivePerformanceModeEnabled = false
    private var isInternalRestartInProgress = false
    private var shouldResumeAfterAudioFocusGain = false
    private var wasDuckedForAudioFocus = false
    // True while the focus request is granted and not lost (a duck keeps it). Play commands
    // that reach ExoPlayer directly through the media session (notification, media buttons,
    // Android Auto) request focus only when this is false.
    private var holdsAudioFocus = false
    private var activeBufferProfile: String? = null
    private var lastMetadataUpdateAtElapsedMs = 0L
    private var lastPlaybackResumedAtElapsedMs: Long? = null
    private val playbackBackStack = ArrayDeque<Station>()
    private val playbackForwardStack = ArrayDeque<Station>()
    private var stationPool: List<Station> = emptyList()
    private var stationPoolJob: Job? = null
    private val maxPlaybackHistorySize = 40
    private val audioManager: AudioManager? = context.getSystemService(AudioManager::class.java)
    private var audioDeviceCallback: AudioDeviceCallback? = null
    // Media attributes for AudioManager.getAudioDevicesForAttributes (API 33+).
    private val mediaPlaybackAttributes: PlatformAudioAttributes by lazy {
        PlatformAudioAttributes.Builder()
            .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
            .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }
    private val isDebuggableApp: Boolean by lazy {
        (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }
    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        controllerScope.launch {
            handleAudioFocusChange(focusChange)
        }
    }
    // Radio alarm on Android 17 (see AlarmSound): the alarm's station, while it plays as an
    // alarm sound; whether the alarm still rings; and whether the service was started by an
    // alarm, i.e. without the rights a start by the user gives it.
    private var alarmSoundStationUuid: String? = null
    private var isAlarmRinging = false

    // From [onAlarmStarting] to [onAlarmOver], on every Android version.
    private var isAlarmActive = false
    private var isServiceStartedByAlarm = false

    // Same listener, so a request with the other usage replaces the one held.
    private fun audioFocusRequest(alarmSound: Boolean): AudioFocusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                PlatformAudioAttributes.Builder()
                    .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(
                        if (alarmSound) PlatformAudioAttributes.USAGE_ALARM else PlatformAudioAttributes.USAGE_MEDIA,
                    )
                    .build(),
            )
            // Accept delayed focus: when getting into the car the head-unit audio
            // route (BT/USB) often isn't established yet, so the initial focus
            // request can't be granted immediately. With delayed gain the system
            // grants focus a moment later via onAudioFocusChange(GAIN); we start
            // the pending station then instead of failing outright.
            .setAcceptsDelayedFocusGain(true)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(audioFocusChangeListener)
            .build()
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            CrashRecorder.step(CrashStep.NETWORK_AVAILABLE)
            controllerScope.launch {
                if (blockPlaybackIfMobileDataForbidden()) return@launch
                handleDefaultNetworkAvailable(network)
            }
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            // Usable = internet validated AND not suspended. In a cellular dead spot the
            // network often stays up and only becomes SUSPENDED (Audit W5).
            val usable = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
            controllerScope.launch {
                if (network != connectivityManager?.activeNetwork) return@launch
                if (blockPlaybackIfMobileDataForbidden()) return@launch
                handleDefaultNetworkValidated(usable)
            }
        }

        override fun onLost(network: Network) {
            CrashRecorder.step(CrashStep.NETWORK_LOST)
            controllerScope.launch {
                networkLossObserved = true
                defaultNetworkValidated = false
                lastNetworkChangeAtElapsedMs = SystemClock.elapsedRealtime()
                evictStreamConnections()
            }
        }
    }

    private val _playerState = MutableStateFlow(PlayerState())
    override val playerState: StateFlow<PlayerState> = _playerState.asStateFlow()

    // FIX 2026-12-14 (Funkloch): OkHttp instead of HttpURLConnection, see
    // streamHttpClient. Timeouts: a live stream sends data all the time — 12 s without a
    // byte means the connection is dead (was 30 s), 8 s to connect (was 15 s).
    private val streamDataSourceFactory = OkHttpDataSource.Factory(streamHttpClient)
        .setUserAgent("RadioWave/1.0")

    // Rewinding the live stream (opt-in). Without a session every start goes the direct way.
    private val rewind = RewindController(
        cacheDirectory = context.cacheDir,
        scope = controllerScope,
        dataSourceFactory = streamDataSourceFactory,
        host = RewindHost(),
        clock = SystemClock::elapsedRealtime,
    )
    override val rewindState: StateFlow<RewindState> = rewind.state

    // False for the radio alarm: it always takes the direct way.
    private var rewindAllowed = true

    init {
        controllerScope.launch(Dispatchers.IO) { runCatching { rewind.deleteLeftovers() } }
        controllerScope.launch { observeRewindSettings() }
        // Reads the small stream-health file off the main thread before the first start.
        controllerScope.launch(Dispatchers.IO) { runCatching { streamHealth.prewarm() } }
        controllerScope.launch {
            settingsState.map { it.allowMobileData }.distinctUntilChanged().collect {
                if (exoPlayer?.playWhenReady == true || _playerState.value.isLoading) {
                    blockPlaybackIfMobileDataForbidden()
                }
            }
        }
        // React to EQ preset changes made from the settings screen — applied
        // immediately to the live Equalizer (if attached) and remembered for
        // the next attach() (station/session change). Derived from settingsState
        // (already stateIn'd against settingsRepository.data above) rather than
        // SettingsRepository's own granular eqPreset Flow, since that property is
        // built in SettingsRepository's own constructor and would observe an
        // unset `data` if a subclass (e.g. a test fake) overrides it.
        controllerScope.launch {
            settingsState
                .map { it.eqPreset }
                .distinctUntilChanged()
                .collect { preset -> equalizerController.applyPreset(preset) }
        }
        controllerScope.launch {
            playerState.map { it.isLoading to it.error }.distinctUntilChanged().collect {
                if (exoPlayer != null) sessionView?.refresh()
            }
        }
        controllerScope.launch {
            RecognizedTitleMerger(nowMs = SystemClock::elapsedRealtime)
                .run(playerState, externalTrackSource.track, ::applyRecognizedTitle)
        }
    }

    /** Applies a decision of [RecognizedTitleMerger] (recognized song in, out, or unmarked). */
    private fun applyRecognizedTitle(decision: RecognizedTitlePolicy.Decision) {
        _playerState.update { it.copy(metadata = RecognizedTitlePolicy.applyTo(it.metadata, decision)) }
        if (decision is RecognizedTitlePolicy.Decision.Unmark) return
        coverArtFetchJob?.cancel()
        publishNowPlayingMetadata()
        if (decision is RecognizedTitlePolicy.Decision.Show) scheduleCoverArtFetch()
    }

    private var onSessionPlayerChanged: ((Player) -> Unit)? = null
    private var sessionView: RadioSessionPlayer? = null

    /** The stream is not running, but it is still wanted and the app is about to try again. */
    private fun isConnecting(): Boolean {
        if (isReleased || isStopping || userPausedPlayback || isPermanentPlaybackFailure) return false
        // A restart stops the player for a moment before it connects again.
        return isInternalRestartInProgress ||
            _playerState.value.isLoading ||
            reconnectJob?.isActive == true ||
            streamFailoverJob?.isActive == true ||
            playbackLostRecoveryJob?.isActive == true ||
            networkRetryJob?.isActive == true
    }

    private fun getOrCreatePlayer(): ExoPlayer {
        return exoPlayer ?: createPlayer(getSelectedBufferProfile(_playerState.value.currentStation?.uuid)).also { player ->
            activeBaseBufferProfile = getSelectedBufferProfile(null)
            setupPlayerListeners(player)
            registerNetworkCallbackIfNeeded()
            registerAudioDeviceCallbackIfNeeded()
            player.volume = if (_playerState.value.isMuted) 0f else 1f
            exoPlayer = player
            // A radio alarm playing over the speaker keeps it on a rebuilt player.
            AlarmSpeakerRoute.onPlayerCreated(player)
            // Media3 assigns the session id asynchronously and reports it through
            // onAudioSessionIdChanged; if it is already known, hand it over now so a
            // preset chosen later still finds the session.
            if (player.audioSessionId != C.AUDIO_SESSION_ID_UNSET) {
                equalizerController.attach(
                    player.audioSessionId,
                    outputAllowsEffect = isEqualizerAllowedOnCurrentOutput(),
                )
            }
            // Notify the session so it re-binds to the freshly created player. Runs on the
            // controller (main) thread, the same looper the player and session use.
            val view = RadioSessionPlayer(player, ::isConnecting) { isAutomotivePerformanceModeEnabled }.also { sessionView = it }
            onSessionPlayerChanged?.invoke(view)
        }
    }

    private fun playerAudioAttributes(alarmSound: Boolean): AudioAttributes =
        AudioAttributes.Builder()
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(if (alarmSound) C.USAGE_ALARM else C.USAGE_MEDIA)
            .build()

    private fun createPlayer(bufferProfile: String): ExoPlayer {
        val bufferDurations = resolveBufferDurations(bufferProfile)

        // Own RenderersFactory: the audio sink gets the VisualizerAudioProcessor in its
        // processor chain. It passes the audio through unchanged.
        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setAudioProcessors(arrayOf(VisualizerAudioProcessor(visualizerTap, silenceMeter = silenceMeter)))
                .build()
        }

        return ExoPlayer.Builder(context, renderersFactory)
            .setAudioAttributes(playerAudioAttributes(AlarmSound.inUse), false)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        bufferDurations.minBufferMs,
                        bufferDurations.maxBufferMs,
                        bufferDurations.bufferForPlaybackMs,
                        bufferDurations.bufferForPlaybackAfterRebufferMs,
                    )
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build(),
            )
            .setMediaSourceFactory(
                RewindController.SourceFactory(
                    rewind = rewind,
                    direct = DefaultMediaSourceFactory(context)
                        .setDataSourceFactory(streamDataSourceFactory)
                        .setLoadErrorHandlingPolicy(RadioLoadErrorHandlingPolicy()),
                ),
            )
            .setHandleAudioBecomingNoisy(!isAlarmActive)
            // CPU wake lock held by Media3 exactly while playing or buffering, released
            // on pause/stop/release. Replaces our own lock, whose 30-min timeout was only
            // renewed on player state changes — long sessions
            // without state changes outlived it.
            // WifiLock stays off on purpose (WIFI_MODE_FULL is a no-op since API 29).
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
            .also { activeBufferProfile = bufferProfile }
    }

    // The profile the running player would have without the per-station boost.
    private var activeBaseBufferProfile: String? = null

    private fun getSelectedBufferProfile(stationUuid: String?): String =
        selectBufferProfile(
            userProfile = settingsState.value.bufferProfile,
            lowLoadMode = isLowLoadModeEnabled(),
            timeshiftGuard = isTimeshiftGuardEnabled(),
            stationBoosted = streamHealth.isBufferBoosted(stationUuid),
        )

    private fun isThermalModeEnabled(): Boolean = settingsState.value.thermalMode

    private fun isLowLoadModeEnabled(): Boolean {
        return isThermalModeEnabled() || isAutomotivePerformanceModeEnabled
    }

    private fun isTimeshiftGuardEnabled(): Boolean = settingsState.value.timeshiftGuard

    private fun isPlaybackBlockedByMobileDataPolicy(): Boolean {
        val allowMobileData = settingsState.value.allowMobileData
        if (allowMobileData) return false

        val manager = connectivityManager ?: return false
        val activeNetwork = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(activeNetwork) ?: return false

        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return true
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return false
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return false

        return true
    }

    /** Stop the data source, not just the audio: paused ExoPlayer can keep buffering. */
    private fun blockPlaybackIfMobileDataForbidden(
        station: Station? = _playerState.value.currentStation,
    ): Boolean {
        if (!isPlaybackBlockedByMobileDataPolicy()) return false
        CrashRecorder.step(CrashStep.MOBILE_DATA_BLOCKED)
        userPausedPlayback = true // returning Wi-Fi must not unexpectedly start playback
        cancelNetworkRetry()
        streamFailoverJob?.cancel()
        reconnectJob?.cancel()
        bufferingWatchdogJob?.cancel()
        playbackLostRecoveryJob?.cancel()
        restartGuardJob?.cancel()
        coverArtFetchJob?.cancel()
        equalizerRouteMonitor.stop()
        shouldResumeAfterAudioFocusGain = false
        exoPlayer?.playWhenReady = false
        exoPlayer?.stop()
        rewind.end()
        abandonAudioFocus()
        _playerState.update {
            it.copy(
                currentStation = station,
                error = PlayerError.MobileDataBlocked,
                isPlaying = false,
                isLoading = false,
                isBuffering = false,
            )
        }
        return true
    }

    private fun resolveBufferDurations(profile: String): BufferDurations {
        return when (profile) {
            AppSettings.BUFFER_SMALL -> BufferDurations(
                minBufferMs = 30_000,
                maxBufferMs = 120_000,
                bufferForPlaybackMs = 1_800,
                bufferForPlaybackAfterRebufferMs = 4_000,
            )

            AppSettings.BUFFER_LARGE -> BufferDurations(
                minBufferMs = 75_000,
                maxBufferMs = 300_000,
                bufferForPlaybackMs = 3_500,
                bufferForPlaybackAfterRebufferMs = 8_000,
            )

            else -> BufferDurations(
                minBufferMs = 55_000,
                maxBufferMs = 210_000,
                bufferForPlaybackMs = 2_800,
                bufferForPlaybackAfterRebufferMs = 6_000,
            )
        }
    }

    private fun recreatePlayerForBufferProfileIfNeeded(stationUuid: String?) {
        val selectedProfile = getSelectedBufferProfile(stationUuid)
        if (activeBufferProfile == null || activeBufferProfile == selectedProfile) return
        // A difference that only comes from the adaptive per-station boost does not justify
        // tearing down a player that is still running (zapping between stations): the boost
        // then applies at the next start from a stopped player. Settings changes (Android
        // Auto, thermal mode, buffer setting) still rebuild as before.
        val playerRunning = exoPlayer?.let {
            it.playWhenReady && (it.playbackState == Player.STATE_READY || it.playbackState == Player.STATE_BUFFERING)
        } == true
        if (playerRunning && activeBaseBufferProfile == getSelectedBufferProfile(null)) return

        // Detach listener BEFORE release so it doesn't get callbacks during teardown.
        exoPlayer?.let { p -> exoPlayerListener?.let { p.removeListener(it) } }
        exoPlayerListener = null
        exoPlayer?.let { p -> analyticsListener?.let { p.removeAnalyticsListener(it) } }
        analyticsListener = null
        // Without the listener no "stopped playing" event arrives for the old player, so
        // end what it started here; the new player restarts both once it plays.
        equalizerRouteMonitor.stop()
        visualizerTap.setPlaybackActive(false)
        exoPlayer?.release()
        exoPlayer = null
        sessionView = null
        CrashRecorder.setPlaying(CrashRecorder.RADIO, false)
        // The Equalizer is attached to the OLD player's audio session, which just died
        // with it — release it now rather than waiting for the new player's
        // onAudioSessionIdChanged to implicitly clean it up via attach()'s own
        // release()-first call. Without this, a stale Equalizer stays registered
        // against a dead session in AudioFlinger for however long it takes the new
        // player to reach a playing state (longer, or indefinite, if audio focus is
        // delayed or playback stalls before that happens).
        equalizerController.release()
    }

    private fun setupPlayerListeners(player: ExoPlayer) {
        // Remove any previous listener instance so we can deterministically clean up
        // on player release. Listeners are stored as a field for symmetry.
        exoPlayerListener?.let { player.removeListener(it) }
        val listener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                recordOutsideCommand(playWhenReady, reason)
                if (playWhenReady) {
                    lastResumeAtElapsedMs = SystemClock.elapsedRealtime()
                } else if (silentSinceElapsedMs == null) {
                    silentSinceElapsedMs = SystemClock.elapsedRealtime()
                }
                // MediaSession commands can reach ExoPlayer without togglePlayPause().
                if (playWhenReady && blockPlaybackIfMobileDataForbidden()) return
                if (playWhenReady &&
                    reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST &&
                    !holdsAudioFocus &&
                    !acquireAudioFocusForSessionPlay(player)
                ) return
                if (playWhenReady) {
                    // Here and not at the callers: play also comes from the notification, the
                    // car and headset keys. A start of our own has just connected anyway.
                    if (!isProgrammaticPlayWhenReady) reconnectLiveIfBehind(player)
                    registerNetworkCallbackIfNeeded()
                } else if (networkRetryStartedAtMs != 0L) {
                    // Paused from outside while waiting for the network.
                    cancelNetworkRetry()
                }
                // Not for a phone call: the station goes on afterwards, still without the user.
                if (!playWhenReady && !shouldResumeAfterAudioFocusGain) leaveAlarmSound()
                // FIX 2026-11-01 (Review P1-2): Play from steering wheel, Android Auto,
                // notification or a BT button bypasses togglePlayPause(). Treat it like a
                // manual resume, otherwise isPermanentPlaybackFailure stays set and every
                // later error is silently ignored (no reconnect after the next dead spot).
                if (playWhenReady &&
                    reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST &&
                    !isInternalRestartInProgress &&
                    !isProgrammaticPlayWhenReady
                ) {
                    resetFailureStateForManualResume()
                }
                if (playWhenReady) rewind.onResumed() else rewind.onPaused(mayBuffer = true)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                CrashRecorder.setPlaying(CrashRecorder.RADIO, isPlaying)
                // The spectrum only runs while audio actually plays; the EQ follows the
                // output route, re-checked periodically while playing.
                visualizerTap.setPlaybackActive(isPlaying)
                equalizerRouteMonitor.setPlaying(isPlaying)
                if (isPlaying && blockPlaybackIfMobileDataForbidden()) return
                val now = SystemClock.elapsedRealtime()
                _playerState.update {
                    val accumulatedDuration = when {
                        !isPlaying && lastPlaybackResumedAtElapsedMs != null -> {
                            it.playedDurationMs + (now - (lastPlaybackResumedAtElapsedMs ?: now)).coerceAtLeast(0L)
                        }
                        else -> it.playedDurationMs
                    }
                    it.copy(
                        isPlaying = isPlaying,
                        sessionStartedAtElapsedMs = when {
                            it.sessionStartedAtElapsedMs != null -> it.sessionStartedAtElapsedMs
                            isPlaying -> now
                            else -> null
                        },
                        playedDurationMs = accumulatedDuration,
                        error = if (isPlaying) null else it.error,
                    )
                }
                if (isPlaying) {
                    lastPlaybackResumedAtElapsedMs = now
                } else {
                    lastPlaybackResumedAtElapsedMs = null
                }
                if (isPlaying) {
                    silentSinceElapsedMs = null
                    userPausedPlayback = false
                    playbackLostRecoveryAttempts = 0
                    playbackLostRecoveryJob?.cancel()
                    ensureForegroundPlaybackServiceRunning()
                } else if (
                    !userPausedPlayback &&
                    !isStopping &&
                    !isInternalRestartInProgress &&
                    _playerState.value.currentStation != null &&
                    player.playWhenReady &&
                    player.playbackState == Player.STATE_READY
                ) {
                    triggerPlaybackLostRecovery(
                        station = _playerState.value.currentStation ?: return,
                        reason = "unexpected-not-playing",
                    )
                } else if (isStopping) {
                    stopForegroundPlaybackServiceIfRunning()
                }
                // Notification updates on transient state changes are no longer needed —
                // Media3's DefaultMediaNotificationProvider redraws automatically from
                // the player's state listeners.
            }

            override fun onPlaybackStateChanged(state: Int) {
                val previousState = lastObservedPlaybackState
                lastObservedPlaybackState = state
                if ((state == Player.STATE_BUFFERING || state == Player.STATE_READY) &&
                    blockPlaybackIfMobileDataForbidden()
                ) return
                when (state) {
                    Player.STATE_BUFFERING -> {
                        // Checked before the restart flag is cleared: a restart's own
                        // BUFFERING is no rebuffer.
                        if (previousState == Player.STATE_READY &&
                            player.playWhenReady &&
                            currentStreamReachedReady &&
                            !isInternalRestartInProgress &&
                            !isStopping &&
                            shouldCountRebuffer(
                                nowMs = SystemClock.elapsedRealtime(),
                                lastNetworkChangeMs = lastNetworkChangeAtElapsedMs,
                                lastResumeMs = lastResumeAtElapsedMs,
                                networkValidated = defaultNetworkValidated,
                            )
                        ) {
                            onRebufferDuringPlayback()
                        }
                        isInternalRestartInProgress = false
                        restartGuardJob?.cancel()
                        logDebug("Player: STATE_BUFFERING")
                        // Every slow attempt without a network would push out what came before.
                        if (networkRetryStartedAtMs == 0L) CrashRecorder.step(CrashStep.RADIO_CONNECTING)
                        startBufferingWatchdog(player)
                    }

                    Player.STATE_READY -> {
                        isInternalRestartInProgress = false
                        restartGuardJob?.cancel()
                        logDebug("Player: STATE_READY")
                        isFirstAttemptAfterReturn = false
                        reconnectAttempts = 0
                        quickRetryCount = 0
                        playbackLostRecoveryAttempts = 0
                        // FIX 2026-11-01 (Review P1-2/P3): a working stream ends the failure
                        // episode; earlier failed URLs get a new chance next time.
                        isPermanentPlaybackFailure = false
                        if (!currentStreamReachedReady) {
                            _playerState.value.currentStation?.streamUrl?.let(streamHealth::recordStartSuccess)
                        }
                        currentStreamReachedReady = true
                        failedStreamUrls.clear()
                        streamFailoverJob?.cancel()
                        reconnectJob?.cancel()
                        bufferingWatchdogJob?.cancel()
                        playbackLostRecoveryJob?.cancel()
                        cancelNetworkRetry()
                        releaseRecoveryWakeLock()
                        // Report click to Radio Browser once per station session so the
                        // community "topclick" rankings reflect actual usage. Opt-out via
                        // Settings -> Storage & Data -> Privacy (on by default).
                        val stationUuid = _playerState.value.currentStation?.uuid
                        if (
                            stationUuid != null &&
                            !clickRegisteredForCurrentSession &&
                            settingsState.value.reportStationClicks
                        ) {
                            clickRegisteredForCurrentSession = true
                            controllerScope.launch {
                                runCatching { stationRepository.registerClick(stationUuid) }
                            }
                        }
                    }

                    Player.STATE_ENDED -> {
                        logDebug("Player: STATE_ENDED")
                        bufferingWatchdogJob?.cancel()
                        maybeRecoverFromLostState(player, reason = "state-ended")
                    }

                    Player.STATE_IDLE -> {
                        logDebug("Player: STATE_IDLE")
                        bufferingWatchdogJob?.cancel()
                        maybeRecoverFromLostState(player, reason = "state-idle")
                    }
                }

                publishBuffering(state)
            }

            override fun onPlayerError(error: PlaybackException) {
                CrashRecorder.step(errorStep(error))
                // Only about the rewind buffer (format, storage, lost position): handled there.
                if (!isStopping && rewind.handleError(error) { restartWithoutRewind() }) return
                // Error handling:
                //  1. bis zu [maxQuickRetries] normale Reconnects (exponentiell, kein 350-ms-
                //     Schnellversuch mehr) — außer der Fehler ist dauerhaft (4xx, Format …),
                //  2. danach wird die URL als gescheitert gemerkt und eine andere Stream-
                //     Variante desselben Senders gesucht ([launchStreamFailover]),
                //  3. nach [maxFailedStreamUrls] URLs oder erschöpften Reconnects: Fehler.
                if (isStopping || userPausedPlayback || isPermanentPlaybackFailure) return
                val station = _playerState.value.currentStation ?: return
                val generation = playbackGeneration
                logError("Player error ${error.errorCode}: ${error.message}", error)
                bufferingWatchdogJob?.cancel()
                playbackLostRecoveryJob?.cancel()
                reconnectJob?.cancel()
                streamFailoverJob?.cancel()

                val permanent = isPermanentForCurrentStream(error)
                if (!permanent && isSlowRetryAttempt && isRetryableNetworkError(error)) {
                    failPlayback(error, permanent = false)
                    return
                }
                if (!permanent &&
                    quickRetryCount < maxQuickRetries &&
                    reconnectAttempts < maxReconnectAttempts
                ) {
                    quickRetryCount++
                    scheduleReconnect(station, delayOverrideMs = null, countAttempt = true)
                    return
                }

                // Deliberately NOT reported to Radio Browser: its API has no "broken"
                // endpoint (the former reportBrokenStream() upvoted the dead station).
                markStreamUrlFailed(station.streamUrl)
                if (failedStreamUrls.size >= maxFailedStreamUrls || reconnectAttempts >= maxReconnectAttempts) {
                    failPlayback(error, permanent)
                    return
                }
                _playerState.update {
                    it.copy(
                        error = null,
                        isPlaying = false,
                        isBuffering = true,
                        isLoading = true,
                    )
                }
                launchStreamFailover(station, generation, error, permanent)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // Android Auto's queue is a real playlist: when the server ends the stream,
                // or a queue entry is picked, ExoPlayer moves on by itself.
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
                ) {
                    onPlayerLeftStation(player, mediaItem, selected = reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
                }
            }

            override fun onMediaMetadataChanged(metadata: MediaMetadata) {
                // Low-load throttle: checked, but the window is only taken when something is
                // actually applied below — an echo must not block the next in-stream title.
                if (metadataThrottleRemainingMs() > 0L) {
                    return
                }
                val station = _playerState.value.currentStation
                val stationName = station?.name?.trim()
                // Once ICY/ID3/Vorbis titles arrive (onMetadata, audio format), title and
                // artist come only through the TitleStabilizer path; here they would be the
                // unsmoothed echo of the same frames. The station name (the MediaItem title
                // that masks in-stream titles) is never a song title.
                val title = metadata.title?.toString()?.trim()
                    ?.takeUnless { streamTitleSourceSeen || it.equals(stationName, ignoreCase = true) }
                val artist = metadata.artist?.toString()?.trim()?.takeUnless { streamTitleSourceSeen }
                // publishNowPlayingMetadata writes `liveArt ?: favicon` back onto the
                // MediaItem, and replaceMediaItem re-fires this callback with that
                // combined metadata — so the station favicon comes back around as
                // artworkUri. Filter it out here: metadata.albumArtUrl must only ever
                // hold GENUINE song art (stream-provided or iTunes-fetched), otherwise
                // scheduleCoverArtFetch would see the favicon echo as "cover already
                // present" and never fetch the real one.
                //
                // Low-load note: artwork is deliberately NOT nulled in automotive/thermal
                // mode anymore — the car is exactly where the user wants covers, and the
                // per-song iTunes cache keeps the cost to one lookup per track.
                // Scheme guard at the SOURCE: in-stream artwork URIs are untrusted input
                // (same trust level as the stream itself). Without this, a file:// or
                // content:// URI would flow into StreamMetadata.albumArtUrl and reach
                // Coil raw in PlayerScreen — the exact sink class closed everywhere else
                // (audit 2026-07-18, H1).
                val albumArtUrl = safeHttpUriOrNull(metadata.artworkUri?.toString())?.toString()
                    ?.takeUnless { it == station?.faviconUrl }
                val hasUsefulMetadata = (!title.isNullOrBlank() && !title.equals(stationName, ignoreCase = true)) ||
                    !artist.isNullOrBlank() ||
                    !albumArtUrl.isNullOrBlank()

                if (!hasUsefulMetadata) {
                    return
                }

                // Track whether anything actually changed so we can skip the
                // foreground-service notification update for duplicate ICY frames.
                var changed = false
                _playerState.update {
                    val previous = it.metadata ?: StreamMetadata()
                    val newTitle = title ?: previous.title
                    val newArtist = artist ?: previous.artist
                    // A different song must not keep the previous song's cover — drop
                    // the inherited art on track change so the station logo shows as
                    // fallback until (if) the iTunes lookup finds the new cover.
                    val songChanged = newTitle != previous.title || newArtist != previous.artist
                    val inheritedArt = previous.albumArtUrl.takeUnless { songChanged }
                    // The raw ICY text only describes the song it came with.
                    val inheritedRawTitle = previous.rawTitle.takeUnless { songChanged }
                    val noChange =
                        !songChanged &&
                            previous.albumArtUrl == (albumArtUrl ?: previous.albumArtUrl)
                    if (noChange) return@update it
                    changed = true
                    it.copy(
                        metadata = previous.copy(
                            title = newTitle,
                            artist = newArtist,
                            albumArtUrl = albumArtUrl ?: inheritedArt,
                            rawTitle = inheritedRawTitle,
                        ),
                    )
                }
                if (!changed) return
                markMetadataUpdateProcessed()
                publishNowPlayingMetadata()
                scheduleCoverArtFetch()
            }

            override fun onMetadata(metadata: Metadata) {
                // ICY, ID3 (HLS/TS/ADTS) and Vorbis comments, see StreamTitleExtractor.
                onInStreamMetadata(metadata)
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE) {
                    maybeUseHlsSegmentTitle(player)
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                equalizerController.attach(
                    audioSessionId,
                    outputAllowsEffect = isEqualizerAllowedOnCurrentOutput(),
                )
            }

            // Stream volume changes accompany most route switches (BT connect/disconnect)
            // — a cheap extra trigger for the EQ check.
            override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) {
                equalizerRouteMonitor.onRouteChanged()
            }
        }
        exoPlayerListener = listener
        player.addListener(listener)

        // Static metadata of the audio format: Vorbis comments of Ogg/Opus/FLAC streams (and
        // the new comments of a chained Ogg stream) or an ID3 header. It never reaches
        // onMetadata.
        analyticsListener?.let { player.removeAnalyticsListener(it) }
        val analytics = object : AnalyticsListener {
            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                format.metadata?.let { onInStreamMetadata(it) }
            }
        }
        analyticsListener = analytics
        player.addAnalyticsListener(analytics)
    }

    private fun onInStreamMetadata(metadata: Metadata) {
        val streamTitle = StreamTitleExtractor.fromMetadata(metadata) ?: return
        streamTitleSourceSeen = true
        onStreamTitleCandidate(streamTitle)
    }

    /**
     * HLS without ID3 titles: some packagers write the song into the `#EXTINF` line. On each
     * playlist refresh the segment at the playback position is looked up (no extra timer).
     */
    private fun maybeUseHlsSegmentTitle(player: Player) {
        if (streamTitleSourceSeen) return
        val manifest = player.currentManifest as? HlsManifest ?: return
        useHlsPlaylistTitle(manifest.mediaPlaylist, player.currentPosition)
    }

    private fun useHlsPlaylistTitle(playlist: HlsMediaPlaylist, positionMs: Long) {
        if (streamTitleSourceSeen) return
        // Grace period: ID3 titles usually arrive with the first segments; only after
        // [HLS_EXTINF_GRACE_REFRESHES] playlist refreshes without them is #EXTINF used.
        hlsRefreshesWithoutTitleSource++
        if (hlsRefreshesWithoutTitleSource <= HLS_EXTINF_GRACE_REFRESHES) return
        val segments = playlist.segments
        if (segments.isEmpty()) return
        val positionUs = positionMs.coerceAtLeast(0L) * 1_000L
        val segment = segments.lastOrNull { it.relativeStartTimeUs <= positionUs } ?: segments.first()
        val title = StreamTitleExtractor.fromHlsSegmentTitle(segment.title) ?: return
        onStreamTitleCandidate(title)
    }

    /**
     * Remembers a stream URL as failed for this session; a failed START (never reached READY,
     * with working internet) also goes into the local reliability memory. Drop-outs after
     * READY and silent streams say little about the URL and are not recorded there.
     */
    private fun markStreamUrlFailed(url: String, silent: Boolean = false) {
        failedStreamUrls.add(url)
        if (shouldRecordStartFailure(currentStreamReachedReady, defaultNetworkValidated, silent)) {
            streamHealth.recordStartFailure(url)
        }
    }

    /** The buffer ran empty during playback (not at the start). */
    private fun onRebufferDuringPlayback() {
        val station = _playerState.value.currentStation ?: return
        if (streamHealth.recordRebuffer(station.uuid)) {
            logWarning("Repeated rebuffering on '${station.name}': larger buffer from its next start")
        }
    }

    /**
     * The audio processor reported ~18 s of digital silence. Once per playback session the
     * stream is treated like a failed one (next variant, or a reconnect of the same URL);
     * after that only [PlayerNotice.SilentStream] is shown.
     */
    private fun handleStreamSilence(generation: Long, sessionPlayer: Player? = exoPlayer) {
        // A report from before a reset (other station, restart, flush) is stale.
        if (generation != silenceMeter.generation) return
        // Silence further back says nothing about the stream now, and switching it would
        // throw the buffer away.
        if (!rewind.isAtLive) {
            silenceMeter.rearm()
            return
        }
        val player = sessionPlayer ?: return
        val state = _playerState.value
        val station = state.currentStation ?: return
        val action = decideSilenceAction(
            isPlaying = player.isPlaying,
            playWhenReady = player.playWhenReady,
            userPaused = userPausedPlayback,
            stopping = isStopping || isReleased,
            muted = state.isMuted,
            ducked = wasDuckedForAudioFocus,
            recoveryBusy = streamFailoverJob?.isActive == true ||
                reconnectJob?.isActive == true ||
                playbackLostRecoveryJob?.isActive == true ||
                isInternalRestartInProgress,
            recoveryAlreadyUsed = silenceRecoveryUsed,
        )
        when (action) {
            // Count afresh: a silence that goes on is reported again once it can be handled.
            SilenceAction.IGNORE -> silenceMeter.rearm()
            SilenceAction.NOTICE -> {
                logWarning("Stream '${station.name}' is silent again; showing a notice only")
                _playerState.update { it.copy(notice = PlayerNotice.SilentStream) }
            }
            SilenceAction.SWITCH_STREAM -> {
                logWarning("Stream '${station.name}' delivers only silence; trying another variant")
                silenceRecoveryUsed = true
                bufferingWatchdogJob?.cancel()
                markStreamUrlFailed(station.streamUrl, silent = true)
                _playerState.update {
                    it.copy(error = null, isPlaying = false, isBuffering = true, isLoading = true)
                }
                launchStreamFailover(
                    station = station,
                    generation = playbackGeneration,
                    error = PlaybackException(
                        "Stream delivers only silence",
                        null,
                        PlaybackException.ERROR_CODE_UNSPECIFIED,
                    ),
                    permanent = false,
                )
            }
        }
    }

    private fun clearSilenceNotice() {
        if (_playerState.value.notice != PlayerNotice.SilentStream) return
        _playerState.update { it.copy(notice = null) }
    }

    /**
     * The player went to another playlist entry than [PlayerState.currentStation]. What is
     * heard and what is shown must never differ: a picked entry ([selected]) starts like any
     * other station, otherwise the current station is connected again.
     */
    private fun onPlayerLeftStation(player: ExoPlayer, item: MediaItem?, selected: Boolean) {
        if (isStopping || isReleased) return
        val station = _playerState.value.currentStation ?: return
        if (item == null || item.localConfiguration?.uri?.toString() == station.streamUrl) return
        // First silence the wrong stream; the IDLE this causes is no lost playback.
        markInternalRestart()
        player.stop()
        if (selected && onQueueItemSelected?.invoke(item.mediaId) == true) return
        logDebug("Player left the current station, connecting it again")
        if (player.playWhenReady) {
            // A stream the server ended: without the neighbours the next end is an ordinary lost
            // stream with its delays and limits, instead of jumping back and forth at once.
            restartStream(player, station, keepQueue = selected)
        } else {
            createMediaItemOrNull(station)?.let { setStationItem(player, station, it, keepQueue = selected) }
        }
    }

    private fun maybeRecoverFromLostState(player: ExoPlayer, reason: String) {
        if (isStopping || userPausedPlayback || isPermanentPlaybackFailure) return
        if (isInternalRestartInProgress) return
        if (!player.playWhenReady) return
        val station = _playerState.value.currentStation ?: return
        triggerPlaybackLostRecovery(station, reason)
    }

    private fun startBufferingWatchdog(player: ExoPlayer) {
        bufferingWatchdogJob?.cancel()
        val stationUuid = _playerState.value.currentStation?.uuid ?: return
        // The longer timeshift-guard window (20 s) only makes sense when the LARGE buffer
        // is actually in use. In low-load mode (automotive / thermal) the buffer is
        // forced to SMALL — use the responsive default (12 s) there.
        val rebufferThresholdMs = if (isTimeshiftGuardEnabled() && !isLowLoadModeEnabled()) {
            timeshiftGuardBufferingStallThresholdMs
        } else {
            defaultBufferingStallThresholdMs
        }
        // A fresh connection (nothing buffered yet) also needs DNS, TCP, TLS and the first
        // audio: give it the full connect + read budget before the first check (Audit W4).
        val stallThresholdMs = when {
            player.bufferedPosition > 0L -> rebufferThresholdMs
            isFirstAttemptAfterReturn -> RETURN_STALL_GRACE_MS
            else -> maxOf(rebufferThresholdMs, STARTUP_STALL_GRACE_MS)
        }

        bufferingWatchdogJob = controllerScope.launch {
            // FIX 2026-12-14 (Funkloch): a stall means "no new data", not "still buffering".
            // If the buffer grew since the last check the connection is alive (just slow) and
            // the watchdog waits another round instead of killing it.
            var lastBufferedMs = player.bufferedPosition
            var waitMs = stallThresholdMs
            while (true) {
                delay(waitMs)
                waitMs = rebufferThresholdMs

                val currentStation = _playerState.value.currentStation ?: return@launch
                if (currentStation.uuid != stationUuid) return@launch
                if (isStopping || userPausedPlayback || isPermanentPlaybackFailure) return@launch
                if (!player.playWhenReady) return@launch
                if (player.playbackState != Player.STATE_BUFFERING) return@launch

                val bufferedMs = player.bufferedPosition
                if (bufferedMs > lastBufferedMs + MIN_BUFFER_PROGRESS_MS) {
                    lastBufferedMs = bufferedMs
                    continue
                }

                logWarning("Buffering stall detected after ${stallThresholdMs}ms")
                triggerPlaybackLostRecovery(currentStation, reason = "buffer-stall")
                return@launch
            }
        }
    }

    private fun triggerPlaybackLostRecovery(station: Station, reason: String) {
        if (playbackLostRecoveryJob?.isActive == true) return
        if (reconnectJob?.isActive == true) return
        // FIX 2026-11-01 (Review P1-1): the IDLE that follows every player error must not
        // start a second recovery next to the stream failover — it used to restart the old,
        // broken URL 700 ms later and kill the freshly selected alternative.
        if (streamFailoverJob?.isActive == true) return
        // Same for the IDLE after the error that started waiting for the network.
        if (networkRetryJob?.isActive == true) return
        if (isStopping || userPausedPlayback || isPermanentPlaybackFailure) return
        if (isInternalRestartInProgress) return

        if (playbackLostRecoveryAttempts >= maxPlaybackLostRecoveryAttempts) {
            logError("Playback lost recovery exhausted: $reason")
            _playerState.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    isLoading = false,
                    error = PlayerError.NetworkError,
                )
            }
            startNetworkRetry(reason = "playback-lost-exhausted")
            return
        }

        playbackLostRecoveryAttempts++
        isFirstAttemptAfterReturn = false
        acquireRecoveryWakeLock()
        logWarning(
            "Playback lost recovery $playbackLostRecoveryAttempts/$maxPlaybackLostRecoveryAttempts ($reason)",
        )

        playbackLostRecoveryJob = controllerScope.launch {
            _playerState.update {
                it.copy(
                    error = null,
                    isBuffering = true,
                    isLoading = true,
                )
            }

            delay(playbackLostRecoveryDelayMs)

            val player = exoPlayer ?: return@launch
            val currentStation = _playerState.value.currentStation ?: return@launch
            if (currentStation.uuid != station.uuid) return@launch
            if (isStopping || userPausedPlayback || isPermanentPlaybackFailure) return@launch
            if (streamFailoverJob?.isActive == true || reconnectJob?.isActive == true) return@launch
            if (!playbackWanted(player)) {
                // Paused from outside meanwhile: no "connecting…" left behind
                _playerState.update { it.copy(isLoading = false, isBuffering = false) }
                releaseRecoveryWakeLock()
                return@launch
            }

            // FIX 2026-11-01: current state, not the captured object — after a failover the
            // station carries a different streamUrl.
            restartStream(player, currentStation)
        }
    }

    /**
     * Entry point for every ICY StreamTitle: runs it through [TitleStabilizer] so flicker
     * (re-sent title with tiny differences, short empty values, slogans) doesn't reach the
     * player, notification, Android Auto or the song history. Real song changes pass at once.
     */
    private fun onStreamTitleCandidate(streamText: String) {
        // Titles come from outside and end up in the session and notification: no endless ones.
        val rawTitle = streamText.take(MAX_STREAM_TITLE_LENGTH)
        val waitMs = metadataThrottleRemainingMs()
        if (waitMs > 0L) {
            // Trailing throttle (low-load mode): keep the newest title and offer it when the
            // window ends, so a song change inside the window is not lost.
            throttledStreamTitle = rawTitle
            if (throttledStreamTitleJob?.isActive != true) {
                val stationUuid = _playerState.value.currentStation?.uuid
                throttledStreamTitleJob = controllerScope.launch {
                    delay(waitMs)
                    val title = throttledStreamTitle ?: return@launch
                    throttledStreamTitle = null
                    if (_playerState.value.currentStation?.uuid != stationUuid) return@launch
                    onStreamTitleCandidate(title)
                }
            }
            return
        }
        throttledStreamTitle = null
        throttledStreamTitleJob?.cancel()
        markMetadataUpdateProcessed()
        val state = _playerState.value
        val station = state.currentStation
        val result = TitleStabilizer.offer(
            shown = shownStreamTitle(state.metadata),
            pending = pendingStreamTitle,
            candidate = rawTitle,
            nowMs = SystemClock.elapsedRealtime(),
            stationKey = station?.uuid,
            stationName = station?.name,
        )
        handleStreamTitleResult(result)
    }

    private fun handleStreamTitleResult(result: TitleStabilizer.Result) {
        pendingStreamTitle = result.pending
        when (val action = result.action) {
            TitleStabilizer.Action.Keep -> {
                if (result.pending == null) streamTitleHoldJob?.cancel()
            }
            is TitleStabilizer.Action.Show -> {
                streamTitleHoldJob?.cancel()
                val text = action.text
                if (text == null) clearStreamTitle() else applyStreamTitle(text)
            }
            is TitleStabilizer.Action.HoldUntil -> {
                streamTitleHoldJob?.cancel()
                val stationUuid = _playerState.value.currentStation?.uuid
                streamTitleHoldJob = controllerScope.launch {
                    delay((action.atMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                    val station = _playerState.value.currentStation
                    if (station?.uuid != stationUuid) return@launch
                    handleStreamTitleResult(
                        TitleStabilizer.onHoldExpired(
                            pending = pendingStreamTitle,
                            nowMs = SystemClock.elapsedRealtime(),
                            stationKey = station?.uuid,
                            stationName = station?.name,
                        ),
                    )
                }
            }
        }
    }

    /** The raw ICY text currently shown, or its parsed parts joined like the station sends them. */
    private fun shownStreamTitle(meta: StreamMetadata?): String? {
        meta ?: return null
        meta.rawTitle?.takeIf { it.isNotBlank() }?.let { return it }
        val title = meta.title?.trim().takeUnless { it.isNullOrBlank() } ?: return null
        val artist = meta.artist?.trim().takeUnless { it.isNullOrBlank() }
        return if (artist != null) "$artist - $title" else title
    }

    /** The station sent an empty title (or only its name) for longer than the hold time. */
    private fun clearStreamTitle() {
        var changed = false
        _playerState.update {
            val previous = it.metadata ?: return@update it
            if (previous.title == null && previous.artist == null && previous.rawTitle == null) return@update it
            // A recognized song (Pixel "Now Playing") stays while the station sends nothing.
            if (!RecognizedTitlePolicy.stationMayClear(previous)) return@update it
            changed = true
            it.copy(metadata = previous.copy(title = null, artist = null, rawTitle = null, albumArtUrl = null))
        }
        if (changed) {
            coverArtFetchJob?.cancel()
            publishNowPlayingMetadata()
        }
    }

    private fun applyStreamTitle(rawTitle: String) {
        val titleText = rawTitle.trim().takeUnless { it.isBlank() } ?: return
        val stationName = _playerState.value.currentStation?.name?.trim()
        if (stationName != null && titleText.equals(stationName, ignoreCase = true)) {
            return
        }
        // Station name or slogan must not replace a recognized song (real song titles do).
        if (!RecognizedTitlePolicy.stationTextReplaces(_playerState.value.metadata, titleText, stationName)) return

        // Separators " - ", " – ", " — ", " | ", " / ", " ~ " (StreamTitleParser). Without one the
        // whole text is the title and there is no artist — it used to be copied into both
        // fields ("Title • Title" in the player).
        val parts = StreamTitleParser.split(titleText)
        val parsedArtist = parts?.artist
        val parsedTitle = parts?.title?.takeUnless { it.isBlank() }

        var changed = false
        _playerState.update {
            val previous = it.metadata ?: StreamMetadata()
            val noChange =
                previous.title == (parsedTitle ?: previous.title) &&
                    previous.artist == parsedArtist
            if (noChange) {
                // Same song: only remember the raw text the stabilizer compares against.
                return@update if (previous.rawTitle == titleText) it else it.copy(metadata = previous.copy(rawTitle = titleText))
            }
            changed = true
            it.copy(
                metadata = previous.copy(
                    title = parsedTitle ?: previous.title,
                    // A new title without artist must not keep the previous song's artist.
                    artist = parsedArtist,
                    rawTitle = titleText,
                    // New song → the previous song's cover is stale. Clear it so the
                    // station logo shows as fallback until the iTunes lookup resolves.
                    albumArtUrl = null,
                ),
            )
        }
        if (changed) {
            publishNowPlayingMetadata()
            scheduleCoverArtFetch()
        }
    }

    /**
     * Mirrors the live now-playing info (parsed ICY title/artist, plus station artwork)
     * onto the *current session MediaItem* so every MediaController — the Android Auto
     * now-playing screen and the Media3 phone notification — reflects the running song,
     * not just the static station name + logo.
     *
     * Why this is necessary: ExoPlayer builds the [MediaMetadata] a controller sees by taking
     * the dynamic in-stream (ICY) metadata and then overlaying the current MediaItem's explicit
     * mediaMetadata on top — MediaItem fields win. Because [createMediaItem] sets the MediaItem
     * title to the station name, the raw ICY title is masked out of that combined metadata. The
     * phone in-app UI shows the song only because it reads [PlayerState.metadata] directly, a
     * path Android Auto has no access to. Writing the parsed values back onto the MediaItem
     * surfaces them to the session.
     *
     * [Player.replaceMediaItem] only swaps the item's metadata; because the stream URI is
     * unchanged it does NOT re-prepare or interrupt playback. The equality guard makes this
     * idempotent and also breaks the re-entrant onMediaMetadataChanged → publish → replace loop
     * (replaceMediaItem itself fires onMediaMetadataChanged again).
     */
    private fun publishNowPlayingMetadata() {
        val player = exoPlayer ?: return
        val index = player.currentMediaItemIndex
        if (index < 0 || index >= player.mediaItemCount) return
        val currentItem = player.currentMediaItem ?: return

        val updatedMetadata = buildNowPlayingMetadata(
            base = currentItem.mediaMetadata,
            station = _playerState.value.currentStation,
            meta = _playerState.value.metadata,
        )

        if (updatedMetadata == currentItem.mediaMetadata) return

        player.replaceMediaItem(
            index,
            currentItem.buildUpon().setMediaMetadata(updatedMetadata).build(),
        )
    }

    /**
     * Debounced lookup of the current song's cover via [coverArtRepository] (iTunes Search,
     * memory-cached per artist|title — genuine "no match" results for 30 min, so a no-cover
     * song doesn't re-hit the network on every ICY repeat). The repository itself returns
     * null without any request when the user disabled online cover lookup.
     *
     * Runs in ALL modes including automotive/thermal low-load — the car is precisely where
     * the user wants covers in the now-playing screen. The debounce collapses the ICY
     * title/artist double-fire on song change into a single lookup.
     *
     * Fallback contract (user requirement): if no cover is found, the lookup fails, or the
     * station sends no usable artist/title, [StreamMetadata.albumArtUrl] simply stays null
     * and [buildNowPlayingMetadata] falls back to the station favicon — logo, never blank.
     */
    private fun scheduleCoverArtFetch() {
        coverArtFetchJob?.cancel()
        val state = _playerState.value
        val meta = state.metadata ?: return
        // Genuine stream-provided art already present — nothing to look up.
        if (!meta.albumArtUrl.isNullOrBlank()) return
        val artist = meta.artist?.trim().takeUnless { it.isNullOrBlank() } ?: return
        val title = meta.title?.trim().takeUnless { it.isNullOrBlank() } ?: return
        val stationUuid = state.currentStation?.uuid ?: return

        coverArtFetchJob = controllerScope.launch {
            delay(coverArtFetchDebounceMs)
            // Scheme guard also on the iTunes result — API responses are parsed JSON
            // and should always be https, but albumArtUrl is a load-bearing sink.
            val coverUrl = runCatching { coverArtRepository.fetchCoverArt(artist, title) }
                .getOrNull()?.let { safeHttpUriOrNull(it)?.toString() } ?: return@launch
            var applied = false
            _playerState.update {
                // Station or song may have moved on while the lookup ran — never
                // attach a cover to a different track than it was fetched for.
                if (it.currentStation?.uuid != stationUuid) return@update it
                val current = it.metadata ?: return@update it
                if (current.title?.trim() != title || current.artist?.trim() != artist) {
                    return@update it
                }
                if (!current.albumArtUrl.isNullOrBlank()) return@update it
                applied = true
                it.copy(metadata = current.copy(albumArtUrl = coverUrl))
            }
            if (applied) publishNowPlayingMetadata()
        }
    }

    /**
     * Pure metadata combination used by [publishNowPlayingMetadata], extracted so the
     * masking-fix behaviour (live song title overriding the station name, artwork fall-back
     * to the station favicon, and the http/https-only scheme guard on both artwork sources)
     * can be unit-tested without a live player.
     *
     * Live song title/artist win when present; otherwise the title falls back to the station
     * name and the artist is cleared. Artwork prefers stream-provided album art, then the
     * station favicon, both filtered through [safeHttpUriOrNull].
     */
    @VisibleForTesting
    internal fun buildNowPlayingMetadata(
        base: MediaMetadata,
        station: Station?,
        meta: StreamMetadata?,
    ): MediaMetadata {
        val liveTitle = meta?.title?.trim().takeUnless { it.isNullOrBlank() }
        val liveArtist = meta?.artist?.trim().takeUnless { it.isNullOrBlank() }
        val liveArt = meta?.albumArtUrl?.let(::safeHttpUriOrNull)

        return base.buildUpon()
            .setTitle(liveTitle ?: station?.name)
            .setArtist(liveArtist)
            // Station name as third text line (Android Auto full-screen player and the
            // phone notification render albumTitle under title/artist). Only while a
            // live song title is showing — otherwise the title IS the station name and
            // it would appear twice.
            .setAlbumTitle(liveTitle?.let { station?.name })
            .setStation(station?.name)
            .setArtworkUri(liveArt ?: safeHttpUriOrNull(station?.faviconUrl))
            .build()
    }

    private fun registerNetworkCallbackIfNeeded() {
        if (isReleased) return
        if (isNetworkCallbackRegistered) return
        val manager = connectivityManager ?: return

        try {
            // Without a network now, the first onAvailable is its return (not just a report).
            if (manager.activeNetwork == null) networkLossObserved = true
            manager.registerDefaultNetworkCallback(networkCallback)
            isNetworkCallbackRegistered = true
        } catch (error: Exception) {
            logWarning("Unable to register network callback: ${error.message}")
        }
    }

    private fun unregisterNetworkCallbackIfNeeded() {
        if (!isNetworkCallbackRegistered) return
        val manager = connectivityManager ?: return

        try {
            manager.unregisterNetworkCallback(networkCallback)
        } catch (error: Exception) {
            logWarning("Unable to unregister network callback: ${error.message}")
        } finally {
            isNetworkCallbackRegistered = false
            // A later registration starts from scratch: its first onAvailable is only a
            // report of the current network (Audit W1).
            lastDefaultNetwork = null
            defaultNetworkValidated = null
            networkLossObserved = false
        }
    }

    /**
     * FIX 2026-12-14 (Funkloch): tracks the VALIDATED state of the default network. Losing it
     * counts as a network loss, getting it back triggers an immediate retry.
     */
    private fun handleDefaultNetworkValidated(validated: Boolean) {
        val previous = defaultNetworkValidated
        if (previous != validated) {
            CrashRecorder.step(if (validated) CrashStep.NETWORK_USABLE else CrashStep.NETWORK_UNUSABLE)
        }
        defaultNetworkValidated = validated
        if (previous != null && previous != validated) lastNetworkChangeAtElapsedMs = SystemClock.elapsedRealtime()
        if (!validated) {
            networkLossObserved = true
            return
        }
        if (previous == false) {
            attemptRecoveryAfterNetworkReturn(force = true)
        }
    }

    /**
     * Restarts the stream right away when the network is back. [force] skips the check for a
     * preceding onLost: a cellular dead spot usually keeps the network "connected" and only
     * loses validation, or Android swaps in a new network without reporting the old one lost.
     */
    private fun attemptRecoveryAfterNetworkReturn(force: Boolean = false) {
        if (isStopping || userPausedPlayback || isPermanentPlaybackFailure) return
        if (!networkLossObserved && !force) return

        val station = _playerState.value.currentStation ?: return
        val player = exoPlayer ?: return
        if (player.isPlaying) {
            rewind.onNetworkReturned()
            return
        }
        if (!playbackWanted(player)) return
        if (isNetworkRetryExpired()) {
            giveUpNetworkRetry()
            return
        }

        val state = _playerState.value
        val shouldRecover = (state.error != null && state.error !is PlayerError.MobileDataBlocked) ||
            state.isLoading || state.isBuffering
        if (!shouldRecover) return

        val now = SystemClock.elapsedRealtime()
        if (lastNetworkRecoveryAt != 0L && now - lastNetworkRecoveryAt < networkRecoveryCooldownMs) return
        lastNetworkRecoveryAt = now

        // A pending backoff (up to 10 s) or the slow retry must not delay the restart: the
        // network is there NOW.
        reconnectJob?.cancel()
        playbackLostRecoveryJob?.cancel()
        networkRetryJob?.cancel()
        streamFailoverJob?.cancel()
        networkLossObserved = false
        playbackLostRecoveryAttempts = 0
        evictStreamConnections()
        // A returning network gives every stream a new chance.
        isSlowRetryAttempt = false
        failedStreamUrls.clear()
        quickRetryCount = 0
        logDebug("Network restored. Triggering fast stream recovery.")
        reconnectAttempts = 0
        scheduleReconnect(station, delayOverrideMs = networkRecoveryDelayMs, countAttempt = false)
        isFirstAttemptAfterReturn = true
    }

    /**
     * After an error the player is idle until the next try, and it reports that only after
     * [scheduleReconnect] has said "connecting": the wait must not look like a pause.
     */
    private fun publishBuffering(playbackState: Int) {
        val recovering = playbackState == Player.STATE_IDLE && !isStopping && !userPausedPlayback &&
            (reconnectJob?.isActive == true || streamFailoverJob?.isActive == true || playbackLostRecoveryJob?.isActive == true)
        val connecting = playbackState == Player.STATE_BUFFERING || recovering
        _playerState.update { it.copy(isBuffering = connecting, isLoading = connecting) }
    }

    private fun scheduleReconnect(
        station: Station,
        delayOverrideMs: Long? = null,
        countAttempt: Boolean = true,
    ) {
        bufferingWatchdogJob?.cancel()
        if (countAttempt) {
            reconnectAttempts++
        }
        isFirstAttemptAfterReturn = false
        val effectiveAttempt = if (reconnectAttempts == 0) 1 else reconnectAttempts
        val delayMs = delayOverrideMs ?: computeReconnectDelayMs(effectiveAttempt)
        reconnectJob?.cancel()

        logDebug("Reconnect $effectiveAttempt/$maxReconnectAttempts in ${delayMs}ms")
        acquireRecoveryWakeLock()

        reconnectJob = controllerScope.launch {
            _playerState.update {
                it.copy(
                    error = null,
                    isBuffering = true,
                    isLoading = true,
                )
            }

            delay(delayMs)

            val player = exoPlayer ?: return@launch
            if (_playerState.value.currentStation?.uuid != station.uuid) return@launch
            // Restart the CURRENT station from the state — after a failover it has a
            // different streamUrl.
            if (isStopping || userPausedPlayback || isPermanentPlaybackFailure) return@launch
            if (!playbackWanted(player)) {
                // Paused from outside meanwhile: no "connecting…" left behind
                _playerState.update { it.copy(isLoading = false, isBuffering = false) }
                releaseRecoveryWakeLock()
                return@launch
            }
            val current = _playerState.value.currentStation ?: return@launch
            restartStream(player, current)
        }
    }

    /**
     * Ends the automatic recovery for this session and shows
     * the mapped error. A permanent error additionally blocks all recovery paths until the
     * user starts or resumes playback.
     */
    private fun failPlayback(
        error: PlaybackException,
        permanent: Boolean = isPermanentForCurrentStream(error),
    ) {
        isPermanentPlaybackFailure = permanent
        // Only an error during wanted playback gets the slow retry — not one that arrives
        // after a pause for a call or for Cast (Audit, minor).
        val playbackWanted = exoPlayer?.playWhenReady == true && !userPausedPlayback
        val waitForNetwork = !permanent && playbackWanted && isRetryableNetworkError(error)
        reconnectJob?.cancel()
        playbackLostRecoveryJob?.cancel()
        bufferingWatchdogJob?.cancel()
        // playWhenReady is the only record that playback is still wanted (see
        // [playbackWanted]); the player itself is idle after the error.
        if (!waitForNetwork) exoPlayer?.playWhenReady = false
        rewind.onPlaybackFailed()
        val mapped = PlayerErrors.map(error)
        _playerState.update {
            it.copy(
                error = mapped,
                isPlaying = false,
                isBuffering = false,
                isLoading = false,
            )
        }
        // FIX 2026-12-14 (Funkloch): a network error is not the end — keep trying slowly.
        if (waitForNetwork) {
            startNetworkRetry(reason = "fail-playback")
        } else {
            cancelNetworkRetry()
        }
    }

    private fun errorStep(error: PlaybackException): CrashStep = when {
        PlayerErrors.map(error) == PlayerError.NetworkError -> CrashStep.PLAYER_ERROR_NETWORK
        error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> CrashStep.PLAYER_ERROR_SERVER
        else -> CrashStep.PLAYER_ERROR
    }

    /** Play and pause on the player itself: car, notification, headset, or the app giving up. */
    private fun recordOutsideCommand(playWhenReady: Boolean, reason: Int) {
        if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
            CrashRecorder.step(CrashStep.PAUSE_OUTPUT_GONE)
        } else if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST && !isProgrammaticPlayWhenReady) {
            CrashRecorder.step(if (playWhenReady) CrashStep.PLAYER_TOLD_TO_PLAY else CrashStep.PLAYER_TOLD_TO_PAUSE)
        }
    }

    /** Any I/O error (network, timeout, 5xx/408/429 — 4xx are permanent) or a live-window slip. */
    private fun isRetryableNetworkError(error: PlaybackException): Boolean =
        error.errorCode in IO_ERROR_CODES ||
            error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW

    /**
     * FIX 2026-12-14 (Funkloch): slow retry after the fast recovery paths gave up. Restarts
     * the current station every [networkRetryIntervalMs] until it plays again, the user
     * pauses/stops/switches, or [networkRetryWindowMs] has passed since the first try.
     */
    private fun startNetworkRetry(reason: String) {
        if (isReleased || isStopping || userPausedPlayback || isPermanentPlaybackFailure) return
        val station = _playerState.value.currentStation ?: return
        if (networkRetryJob?.isActive == true) return
        if (networkRetryRounds >= maxNetworkRetryRounds || isNetworkRetryExpired()) {
            logWarning("Network retry window exhausted ($reason)")
            giveUpNetworkRetry()
            return
        }
        if (networkRetryStartedAtMs == 0L) {
            networkRetryStartedAtMs = SystemClock.elapsedRealtime().coerceAtLeast(1L)
            CrashRecorder.step(CrashStep.WAITING_FOR_NETWORK)
        }
        _playerState.update { it.copy(notice = PlayerNotice.WaitingForNetwork) }
        val generation = playbackGeneration
        acquireRecoveryWakeLock()
        logWarning("Waiting for the network ($reason), next try in ${networkRetryIntervalMs}ms")
        networkRetryJob = controllerScope.launch {
            var lastBufferedMs = exoPlayer?.bufferedPosition ?: 0L
            while (true) {
                delay(networkRetryIntervalMs)
                if (generation != playbackGeneration) return@launch
                if (isStopping || userPausedPlayback || isPermanentPlaybackFailure) return@launch
                val current = _playerState.value.currentStation ?: return@launch
                if (current.uuid != station.uuid) return@launch
                val player = exoPlayer ?: return@launch
                if (player.isPlaying) return@launch
                if (!playbackWanted(player)) {
                    cancelNetworkRetry()
                    return@launch
                }
                if (isNetworkRetryExpired()) {
                    giveUpNetworkRetry()
                    return@launch
                }
                // Another recovery path is busy, or a connection is loading data: let it
                // finish instead of tearing it down (Audit W3).
                val bufferedMs = player.bufferedPosition
                val loadingProgress = player.playbackState == Player.STATE_BUFFERING &&
                    bufferedMs > lastBufferedMs + MIN_BUFFER_PROGRESS_MS
                lastBufferedMs = bufferedMs
                if (reconnectJob?.isActive == true ||
                    streamFailoverJob?.isActive == true ||
                    playbackLostRecoveryJob?.isActive == true ||
                    loadingProgress
                ) continue
                networkRetryRounds++
                // A fresh budget for the fast paths, as after a manual resume.
                reconnectAttempts = 0
                quickRetryCount = 0
                playbackLostRecoveryAttempts = 0
                failedStreamUrls.clear()
                isSlowRetryAttempt = true
                isFirstAttemptAfterReturn = false
                _playerState.update { it.copy(error = null, isBuffering = true, isLoading = true) }
                restartStream(player, current)
                return@launch
            }
        }
    }

    // Audit 1.0.21: every recovery path calls acquire(), and a timeout on a non-counted
    // wake lock starts over with each call. The deadline is fixed at the first acquire, so
    // one dead spot never keeps the CPU awake longer than the retry window plus a minute.
    private var recoveryWakeLockDeadlineMs = 0L

    private fun acquireRecoveryWakeLock() {
        val now = SystemClock.elapsedRealtime()
        if (recoveryWakeLockDeadlineMs == 0L) {
            recoveryWakeLockDeadlineMs = now + networkRetryWindowMs + 60_000L
        }
        val remainingMs = recoveryWakeLockDeadlineMs - now
        if (remainingMs <= 0L) return
        runCatching { recoveryWakeLock?.acquire(remainingMs) }
    }

    private fun releaseRecoveryWakeLock() {
        recoveryWakeLockDeadlineMs = 0L
        runCatching { if (recoveryWakeLock?.isHeld == true) recoveryWakeLock.release() }
    }

    /**
     * Audit 1.0.21: a pause through the media session (notification, Bluetooth button,
     * steering wheel, Android Auto) reaches ExoPlayer directly and clears playWhenReady
     * without going through togglePlayPause(). No automatic recovery may start the stream
     * again then — otherwise a returning network would start the radio in a pocket.
     */
    private fun playbackWanted(player: Player): Boolean = player.playWhenReady

    /** Drops every pooled stream connection; called when the network changes or is lost. */
    private fun evictStreamConnections() {
        runCatching { streamHttpClient.connectionPool.evictAll() }
        // Edge servers found on the old network may not be the right ones on the new one.
        preloadedRedirects.clear()
    }

    /**
     * onAvailable: the first report after registering only records the network (Audit W1).
     * A different network than before — or one that follows a reported loss — is a reason
     * to retry at once.
     */
    private fun handleDefaultNetworkAvailable(network: Network) {
        val previous = lastDefaultNetwork
        lastDefaultNetwork = network
        if (previous != null && previous != network) {
            lastNetworkChangeAtElapsedMs = SystemClock.elapsedRealtime()
            evictStreamConnections()
            attemptRecoveryAfterNetworkReturn(force = true)
        } else {
            attemptRecoveryAfterNetworkReturn(force = false)
        }
    }

    private fun cancelNetworkRetry() {
        networkRetryJob?.cancel()
        networkRetryJob = null
        networkRetryRounds = 0
        networkRetryStartedAtMs = 0L
        isSlowRetryAttempt = false
        _playerState.update { if (it.notice == PlayerNotice.WaitingForNetwork) it.copy(notice = null) else it }
        releaseRecoveryWakeLock()
    }

    private fun isNetworkRetryExpired(): Boolean =
        networkRetryStartedAtMs != 0L &&
            SystemClock.elapsedRealtime() - networkRetryStartedAtMs > networkRetryWindowMs + NETWORK_RETRY_GRACE_MS

    /**
     * No network for too long: the error stays, and from now on only the user starts the radio
     * again. Audio focus goes back, so another app may resume.
     */
    private fun giveUpNetworkRetry() {
        CrashRecorder.step(CrashStep.GAVE_UP_WAITING)
        cancelNetworkRetry()
        exoPlayer?.playWhenReady = false
        abandonAudioFocus()
        _playerState.update {
            it.copy(
                error = it.error ?: PlayerError.NetworkError,
                isPlaying = false,
                isBuffering = false,
                isLoading = false,
            )
        }
    }

    /**
     * Looks for another stream of the same
     * station among the locally known variants and continues with it; gives up with
     * [failPlayback] when none is left.
     */
    private fun launchStreamFailover(
        station: Station,
        generation: Long,
        error: PlaybackException,
        permanent: Boolean,
    ) {
        playbackLostRecoveryJob?.cancel()
        streamFailoverJob = controllerScope.launch {
            val variants = try {
                stationRepository.getCachedStationVariants(station)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            if (!isActive) return@launch
            if (generation != playbackGeneration) return@launch
            if (isStopping || userPausedPlayback || isPermanentPlaybackFailure) return@launch
            if (_playerState.value.currentStation?.streamUrl != station.streamUrl) return@launch

            val alternative = selectFailoverStream(
                station,
                variants,
                failedStreamUrls,
                isUnreliable = streamHealth::isUnreliable,
                reliabilityScore = streamHealth::score,
            )
            if (alternative == null) {
                // FIX 2026-11-01 (Review P2-1): most stations have no known alternative URL.
                // For a transient error (dead spot, tunnel) keep the v1.0.19 behaviour:
                // exponential backoff up to maxReconnectAttempts on the same URL.
                if (!permanent && reconnectAttempts < maxReconnectAttempts) {
                    scheduleReconnect(station, delayOverrideMs = null, countAttempt = true)
                } else {
                    failPlayback(error, permanent)
                }
                return@launch
            }
            val next = station.copy(
                streamUrl = alternative.streamUrl,
                codec = alternative.codec,
                bitrate = alternative.bitrate,
            )
            quickRetryCount = 0
            currentStreamReachedReady = false
            coverArtFetchJob?.cancel()
            _playerState.update { it.copy(currentStation = next) }
            scheduleReconnect(next, delayOverrideMs = failoverRestartDelayMs, countAttempt = true)
        }
    }

    /** FIX 2026-11-01 (Review P2-2): see [isPermanentStreamError]. */
    private fun isPermanentForCurrentStream(error: PlaybackException): Boolean =
        isPermanentStreamError(error, streamWasReady = currentStreamReachedReady)

    /** A user-initiated resume gives every stream a new chance. */
    private fun resetFailureStateForManualResume() {
        cancelNetworkRetry()
        // A manual resume is a new playback session for the silence check, too.
        silenceRecoveryUsed = false
        silenceMeter.rearm()
        clearSilenceNotice()
        isPermanentPlaybackFailure = false
        failedStreamUrls.clear()
        quickRetryCount = 0
        reconnectAttempts = 0
        playbackLostRecoveryAttempts = 0
    }

    private fun computeReconnectDelayMs(attempt: Int): Long {
        val exponential = initialReconnectDelayMs * (1 shl (attempt - 1))
        return min(exponential, maxReconnectDelayMs)
    }

    /** Returns null if the URI scheme is not allowed — callers handle by setting StreamBroken error. */
    private fun createMediaItemOrNull(station: Station): MediaItem? {
        val scheme = Uri.parse(station.streamUrl).scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            logWarning("Rejected stream URI with scheme '$scheme' for '${station.name}'")
            return null
        }
        return createMediaItem(station)
    }

    private fun createMediaItem(station: Station): MediaItem {
        return MediaItem.Builder()
            .setUri(station.streamUrl)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(station.name)
                    .setArtworkUri(safeHttpUriOrNull(station.faviconUrl))
                    .build(),
            )
            .build()
    }

    /**
     * `faviconUrl` comes from the same community-editable Radio Browser API field as
     * `streamUrl` (see [createMediaItemOrNull]'s scheme check), so it needs the same
     * http/https-only guard — otherwise a station with `favicon = "file:///..."` or
     * `"content://..."` would have that URI handed straight to the media session /
     * notification / Coil image loader, which can resolve local files and other apps'
     * exported content providers.
     */
    private fun safeHttpUriOrNull(url: String?): Uri? {
        if (url.isNullOrBlank()) return null
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase()
        return if (scheme == "http" || scheme == "https") uri else null
    }

    /** The next IDLE belongs to a restart of our own and is no lost playback. */
    private fun markInternalRestart() {
        isInternalRestartInProgress = true
        restartGuardJob?.cancel()
        restartGuardJob = controllerScope.launch {
            delay(2_000L)
            isInternalRestartInProgress = false
        }
    }

    /**
     * Loads [item] for [station]. [keepQueue]: it is the station that was on, connected again, so
     * only its own entry changes (after a failover its address too) and Android Auto keeps the
     * neighbours for next/previous.
     */
    private fun setStationItem(player: ExoPlayer, station: Station, item: MediaItem, keepQueue: Boolean) {
        val items = if (keepQueue && player.mediaItemCount > 1) {
            List(player.mediaItemCount, player::getMediaItemAt)
        } else {
            emptyList()
        }
        val index = items.indexOfFirst { entry ->
            entry.localConfiguration?.uri?.toString() == station.streamUrl ||
                entry.mediaId.substringAfter(QUEUE_ID_PREFIX) == station.uuid
        }
        if (index < 0) {
            player.setMediaItem(item)
            return
        }
        val updated = items.toMutableList()
        updated[index] = items[index].buildUpon().setUri(station.streamUrl).build()
        player.setMediaItems(updated, index, C.TIME_UNSET)
    }

    private fun restartStream(player: ExoPlayer, station: Station, keepQueue: Boolean = true) {
        if (blockPlaybackIfMobileDataForbidden(station)) return
        // Validate URI first — if invalid, surface a player error instead of crashing.
        val mediaItem = createMediaItemOrNull(station)
        if (mediaItem == null) {
            _playerState.update {
                it.copy(
                    error = PlayerError.StreamBroken,
                    isPlaying = false,
                    isBuffering = false,
                    isLoading = false,
                )
            }
            return
        }
        markInternalRestart()
        // Before stop(): reads the position the user has reached.
        rewind.start(station, allowed = rewindAllowed)
        player.stop()
        setStationItem(player, station, mediaItem, keepQueue)
        player.prepare()
        // Listener events are delivered synchronously here; the flag tells the listener
        // that this is an automatic restart, not a user resume (Audit W2).
        isProgrammaticPlayWhenReady = true
        try {
            player.playWhenReady = true
        } finally {
            isProgrammaticPlayWhenReady = false
        }
    }

    // Rewind ----------------------------------------------------------------------------------

    private suspend fun observeRewindSettings() {
        var wasEnabled: Boolean? = null
        settingsState.map { it.rewindEnabled to it.rewindWindowMinutes }.distinctUntilChanged()
            .collect { (enabled, windowMinutes) ->
                val before = wasEnabled
                wasEnabled = enabled
                if (before == null) return@collect
                if (before == enabled) {
                    rewind.setWindowMinutes(windowMinutes)
                    return@collect
                }
                // Switched on or off: the running station changes to the other way right now,
                // unless it goes the direct way either way (radio alarm, other format).
                val wasActive = rewind.isActive
                rewind.end()
                if (!enabled && !wasActive) return@collect
                val player = exoPlayer ?: return@collect
                val station = _playerState.value.currentStation ?: return@collect
                if (enabled && (!rewindAllowed || !rewind.canStart(station))) return@collect
                if (player.playWhenReady && player.playbackState != Player.STATE_IDLE) {
                    restartStream(player, station)
                } else {
                    // Paused: resuming starts the station afresh.
                    player.stop()
                }
            }
    }

    /** The buffer cannot be used for this station: start it the direct way. */
    private fun restartWithoutRewind() {
        val player = exoPlayer ?: return
        val station = _playerState.value.currentStation ?: return
        when {
            !playbackWanted(player) -> player.stop()
            player.mediaItemCount == 0 -> restartStream(player, station)
            blockPlaybackIfMobileDataForbidden(station) -> Unit
            // Keeps the queue of Android Auto.
            else -> reloadMediaItems(player)
        }
    }

    /** The same media items again, so the player asks for new sources; no title flickers. */
    private fun reloadMediaItems(player: Player) {
        markInternalRestart()
        val items = List(player.mediaItemCount, player::getMediaItemAt)
        player.setMediaItems(items, player.currentMediaItemIndex, C.TIME_UNSET)
        player.prepare()
    }

    override fun rewindBy(deltaMs: Long) = rewind.moveBy(deltaMs)

    override fun rewindToTime(broadcastMs: Long) = rewind.moveToTime(broadcastMs)

    override fun rewindToSong(songId: Long) = rewind.moveToSong(songId)

    override fun returnToLive() {
        if (!rewind.isActive) return
        // "Back to live" while paused means: play.
        if (exoPlayer?.playWhenReady == false) togglePlayPause()
        rewind.goLive()
    }

    private inner class RewindHost : RewindController.Host {
        private val wakeLock: PowerManager.WakeLock? by lazy {
            runCatching {
                context.getSystemService(PowerManager::class.java)
                    ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RadioWave:rewindPause")
                    ?.apply { setReferenceCounted(false) }
            }.getOrNull()
        }

        override val config: RewindController.Config
            get() = settingsState.value.let {
                RewindController.Config(it.rewindEnabled, it.rewindWindowMinutes, it.rewindWhilePaused)
            }

        override val player: Player? get() = exoPlayer

        override fun isUnmeteredNetwork(): Boolean {
            val manager = connectivityManager ?: return false
            val capabilities = manager.activeNetwork?.let(manager::getNetworkCapabilities) ?: return false
            return !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }

        override fun setPausedBuffering(active: Boolean) {
            runCatching {
                if (active) {
                    wakeLock?.acquire(config.windowMinutes * 60_000L + 60_000L)
                } else if (wakeLock?.isHeld == true) {
                    wakeLock?.release()
                }
            }
        }

        override fun reloadPlayer() {
            val player = exoPlayer ?: return
            if (player.mediaItemCount == 0) return
            clearSilenceNotice()
            reloadMediaItems(player)
        }

        override fun onTitle(raw: String) {
            streamTitleSourceSeen = true
            onStreamTitleCandidate(raw)
        }

        override fun onJump(raw: String?) = showTitleAfterJump(raw)

        override fun onReplayChanged(replay: Boolean) {
            _playerState.update { it.copy(isReplay = replay) }
        }
    }

    /** After a jump the title there applies at once; nothing is held back or smoothed. */
    private fun showTitleAfterJump(raw: String?) {
        streamTitleHoldJob?.cancel()
        pendingStreamTitle = null
        throttledStreamTitleJob?.cancel()
        throttledStreamTitle = null
        val shown = shownStreamTitle(_playerState.value.metadata)
        val sameSong = shown != null && raw != null && TitleStabilizer.isSameTitle(shown, raw)
        _playerState.update {
            it.copy(jumpCount = it.jumpCount + 1, metadata = if (sameSong) it.metadata else null)
        }
        if (sameSong) return
        coverArtFetchJob?.cancel()
        if (raw.isNullOrBlank()) publishNowPlayingMetadata() else applyStreamTitle(raw)
        // The bare station name is not applied as a title: show the station again.
        if (_playerState.value.metadata == null) publishNowPlayingMetadata()
    }

    private suspend fun handleAudioFocusChange(focusChange: Int) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                CrashRecorder.step(CrashStep.FOCUS_LOST)
                holdsAudioFocus = false
                pausePlaybackForAudioFocus(resumeWhenFocusReturns = false)
                abandonAudioFocus()
                // A start that waited for the focus is off now.
                _playerState.update { it.copy(isLoading = false, isBuffering = false) }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                CrashRecorder.step(CrashStep.FOCUS_LOST)
                holdsAudioFocus = false
                pausePlaybackForAudioFocus(resumeWhenFocusReturns = true)
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // Never pause for a duck request. Pausing a live stream
                // left it a few seconds behind live after every navigation prompt (the
                // buffer kept growing until the connection broke). With the setting on
                // the stream now keeps running silently and is audible again, live, as
                // soon as focus returns; otherwise it plays on at 25 %.
                duckPlaybackForAudioFocus(silent = settingsState.value.pauseForNavigation)
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                CrashRecorder.step(CrashStep.FOCUS_GAINED)
                holdsAudioFocus = true
                resumePlaybackAfterAudioFocusGainIfNeeded()
            }
        }
    }

    /**
     * Play command that bypassed [togglePlayPause] (media session: notification, media
     * buttons, Android Auto) while focus isn't held — e.g. after a permanent focus loss.
     * Since Android 17 a request from the background can also be refused
     * (AUDIOFOCUS_REQUEST_FAILED). Returns true when playback may continue; otherwise the
     * player is paused and the state shows why, so it never sits silently in "playing".
     */
    private fun acquireAudioFocusForSessionPlay(player: ExoPlayer): Boolean {
        return when (requestAudioFocus()) {
            AudioFocusResult.GRANTED -> true
            AudioFocusResult.DELAYED -> {
                player.pause()
                // A play from the session is a user resume: without this a pause made
                // earlier in the app would block the resume once focus is granted (e.g.
                // play over Bluetooth during a call) and the UI would stay in "loading".
                userPausedPlayback = false
                shouldResumeAfterAudioFocusGain = _playerState.value.currentStation != null
                _playerState.update { it.copy(error = null, isLoading = true, isBuffering = true) }
                false
            }
            AudioFocusResult.FAILED -> {
                player.pause()
                shouldResumeAfterAudioFocusGain = false
                _playerState.update {
                    it.copy(
                        error = PlayerError.AudioBusy,
                        isPlaying = false,
                        isLoading = false,
                        isBuffering = false,
                    )
                }
                false
            }
        }
    }

    private fun pausePlaybackForAudioFocus(resumeWhenFocusReturns: Boolean) {
        // A running failover is dropped.
        playbackGeneration++
        streamFailoverJob?.cancel()
        val player = exoPlayer ?: return
        val shouldResume = resumeWhenFocusReturns &&
            !userPausedPlayback &&
            _playerState.value.currentStation != null &&
            // The last one: waiting already, e.g. the call that rang is answered now.
            (player.isPlaying || player.playWhenReady || shouldResumeAfterAudioFocusGain)
        cancelNetworkRetry()
        reconnectJob?.cancel()
        bufferingWatchdogJob?.cancel()
        playbackLostRecoveryJob?.cancel()
        player.volume = if (_playerState.value.isMuted) 0f else 1f
        // Before the pause: its listener has to know whether playback goes on afterwards.
        shouldResumeAfterAudioFocusGain = shouldResume
        player.pause()
        unregisterNetworkCallbackIfNeeded()
        shouldResumeAfterAudioFocusGain = shouldResume
        wasDuckedForAudioFocus = false
    }

    private fun duckPlaybackForAudioFocus(silent: Boolean = false) {
        val player = exoPlayer ?: return
        if (_playerState.value.isMuted) return
        player.volume = if (silent) 0f else NAVIGATION_DUCK_VOLUME
        wasDuckedForAudioFocus = true
    }

    private fun restoreVolumeAfterDuck() {
        if (!wasDuckedForAudioFocus) return
        applyAudibleVolume()
    }

    /**
     * Volume as the user set it: 0 when muted, full otherwise. Used on every focus
     * grant without looking at [wasDuckedForAudioFocus] — pause and abandonAudioFocus()
     * clear that flag but leave the player at the ducked 25 %, so the flag alone can't
     * tell whether a duck is still in effect.
     */
    private fun applyAudibleVolume() {
        exoPlayer?.volume = if (_playerState.value.isMuted) 0f else 1f
        wasDuckedForAudioFocus = false
    }

    private fun resumePlaybackAfterAudioFocusGainIfNeeded() {
        val player = exoPlayer ?: return
        restoreVolumeAfterDuck()
        if (!shouldResumeAfterAudioFocusGain) return
        shouldResumeAfterAudioFocusGain = false

        if (_playerState.value.currentStation == null) return
        if (userPausedPlayback) return
        if (blockPlaybackIfMobileDataForbidden()) return

        registerNetworkCallbackIfNeeded()
        val currentStation = _playerState.value.currentStation
        if (currentStation != null && (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED)) {
            restartStream(player, currentStation)
        } else {
            player.playWhenReady = true
            player.play()
        }
    }

    /**
     * After a phone call or a pause the buffer still holds the seconds from before: they would play
     * first, then the stale connection breaks and the station jumps to live. Connect again
     * instead. The whole playlist is set, so Android Auto keeps its queue, and the player stays
     * prepared, so the notification and the foreground service stay too.
     */
    private fun reconnectLiveIfBehind(player: ExoPlayer) {
        val silentSince = silentSinceElapsedMs ?: return
        if (SystemClock.elapsedRealtime() - silentSince < RECONNECT_LIVE_AFTER_SILENCE_MS) return
        if (player.playbackState != Player.STATE_READY && player.playbackState != Player.STATE_BUFFERING) return
        silentSinceElapsedMs = null
        val items = List(player.mediaItemCount, player::getMediaItemAt)
        player.setMediaItems(items, player.currentMediaItemIndex, C.TIME_UNSET)
    }

    private enum class AudioFocusResult { GRANTED, DELAYED, FAILED }

    private fun requestAudioFocus(alarmSound: Boolean = AlarmSound.inUse): AudioFocusResult {
        // Every radio start/resume passes here (app, session, recovery): stop a running
        // podcast first so both never play at once.
        playbackCoordinator.onPlaybackStarting(PlaybackSource.RADIO)
        val manager = audioManager ?: return AudioFocusResult.GRANTED.also {
            holdsAudioFocus = true
            applyAudibleVolume()
        }
        // Android 17 refuses focus to background apps without a while-in-use foreground
        // service (AUDIOFOCUS_REQUEST_FAILED, or an exception in hardening test mode).
        val result = try {
            manager.requestAudioFocus(audioFocusRequest(alarmSound))
        } catch (error: RuntimeException) {
            logWarning("Audio focus request rejected: ${error.message}")
            AudioManager.AUDIOFOCUS_REQUEST_FAILED
        }
        return when (result) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                holdsAudioFocus = true
                // An immediate grant arrives as a return value, not as GAIN — so the
                // duck from an earlier CAN_DUCK would otherwise stick at 25 %.
                applyAudibleVolume()
                AudioFocusResult.GRANTED
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                holdsAudioFocus = false
                CrashRecorder.step(CrashStep.FOCUS_DELAYED)
                AudioFocusResult.DELAYED
            }
            else -> {
                holdsAudioFocus = false
                CrashRecorder.step(CrashStep.FOCUS_REFUSED)
                AudioFocusResult.FAILED
            }
        }
    }

    private fun abandonAudioFocus() {
        holdsAudioFocus = false
        val manager = audioManager ?: return
        shouldResumeAfterAudioFocusGain = false
        wasDuckedForAudioFocus = false
        manager.abandonAudioFocusRequest(audioFocusRequest(AlarmSound.inUse))
    }

    override fun enterAlarmSound(stationUuid: String, force: Boolean) {
        if (!AlarmSound.isNeeded && !force) return
        alarmSoundStationUuid = stationUuid
        isAlarmRinging = true
        isServiceStartedByAlarm = true
        if (AlarmSound.inUse) return
        AlarmSound.inUse = true
        exoPlayer?.setAudioAttributes(playerAudioAttributes(alarmSound = true), false)
    }

    override fun onAlarmStarting() {
        isAlarmActive = true
        exoPlayer?.setHandleAudioBecomingNoisy(false)
    }

    override fun onAlarmOver() {
        isAlarmActive = false
        exoPlayer?.setHandleAudioBecomingNoisy(true)
        isAlarmRinging = false
        tryLeaveAlarmSound()
    }

    override fun onAppVisible() {
        if (!isAlarmRinging) tryLeaveAlarmSound()
        if (!isServiceStartedByAlarm) return
        isServiceStartedByAlarm = false
        // Started again while the app is visible, the service may play media sound from now
        // on, also after the app is left.
        if (isForegroundServiceRunning) {
            CrashRecorder.step(CrashStep.ASK_RADIO_SERVICE)
            runCatching { context.startService(PlaybackServiceIntents.appStart(context)) }
                .onFailure { logWarning("Unable to refresh the playback service: ${it.message}") }
        }
    }

    /**
     * Back to a media sound without a gap in what is heard. Android 17 would silence media
     * sound here if nobody has touched the phone since the alarm; it tells through the audio
     * focus. Then the station stays an alarm sound until it is paused or the app is opened.
     */
    private fun tryLeaveAlarmSound() {
        if (!AlarmSound.inUse || shouldResumeAfterAudioFocusGain) return
        if (exoPlayer?.playWhenReady == true && !isMediaSoundAllowed()) return
        leaveAlarmSound()
    }

    private fun isMediaSoundAllowed(): Boolean {
        val manager = audioManager ?: return true
        val result = runCatching { manager.requestAudioFocus(audioFocusRequest(alarmSound = false)) }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) holdsAudioFocus = true
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun leaveAlarmSound() {
        if (!AlarmSound.inUse) return
        AlarmSound.inUse = false
        alarmSoundStationUuid = null
        isAlarmRinging = false
        val player = exoPlayer
        player?.setAudioAttributes(playerAudioAttributes(alarmSound = false), false)
        AlarmSpeakerRoute.releaseMediaRoute()
        if (!AlarmSound.restoreVolumeAfterwards) return
        AlarmSound.restoreVolumeAfterwards = false
        if (player?.isPlaying == true) {
            // The last moments of the alarm sound must not jump to the phone's alarm volume.
            controllerScope.launch {
                delay(ALARM_SOUND_SETTLE_MS)
                if (!AlarmSound.inUse) AlarmVolumeStore.restore(context)
            }
        } else {
            AlarmVolumeStore.restore(context)
        }
    }

    private suspend fun ensureStationPoolLoaded(): List<Station> {
        if (stationPool.isNotEmpty()) return stationPool

        // Deduplicate concurrent loads: the first caller launches the fetch, later
        // callers join the same job. (The job was historically never assigned, making
        // this guard a silent no-op — audit 2026-07-18, L1.)
        stationPoolJob?.join()
        if (stationPool.isNotEmpty()) return stationPool

        val job = controllerScope.launch {
            val loaded = stationRepository.getTopStations().firstOrNull().orEmpty()
                .filter { it.streamUrl.isNotBlank() }
                .distinctBy { it.uuid }
            if (loaded.isNotEmpty()) {
                stationPool = loaded
            }
        }
        stationPoolJob = job
        job.join()
        return stationPool
    }

    private fun rememberCurrentStationForBackNavigation(nextStation: Station) {
        val currentStation = _playerState.value.currentStation ?: return
        if (currentStation.uuid == nextStation.uuid) return
        if (playbackBackStack.lastOrNull()?.uuid == currentStation.uuid) return

        playbackBackStack.addLast(currentStation)
        while (playbackBackStack.size > maxPlaybackHistorySize) {
            playbackBackStack.removeFirst()
        }
    }

    private fun playStationFromNavigation(
        target: Station,
        prepare: suspend (Station) -> Station? = { it },
        onStarting: () -> Unit = {},
    ) {
        controllerScope.launch {
            val station = prepare(target) ?: return@launch
            onStarting()
            rewindAllowed = true
            playStation(station, addCurrentToBackStack = false, clearForwardStack = false)
        }
    }

    private suspend fun pickNextStationCandidate(): Station? {
        val currentStationUuid = _playerState.value.currentStation?.uuid
        val currentPool = ensureStationPoolLoaded()

        if (currentPool.isEmpty()) return null

        val candidates = currentPool.filterNot { it.uuid == currentStationUuid }
        return if (candidates.isNotEmpty()) {
            candidates.random()
        } else {
            currentPool.random()
        }
    }

    private suspend fun playStation(
        station: Station,
        addCurrentToBackStack: Boolean,
        clearForwardStack: Boolean,
    ) {
        if (addCurrentToBackStack) {
            rememberCurrentStationForBackNavigation(station)
        }
        if (clearForwardStack) {
            playbackForwardStack.clear()
        }
        startPlayback(station)
    }

    override suspend fun playStation(station: Station) {
        playStation(station, allowRewind = true)
    }

    override suspend fun playStation(station: Station, allowRewind: Boolean) {
        rewindAllowed = allowRewind
        playStation(
            station = station,
            addCurrentToBackStack = true,
            clearForwardStack = true,
        )
    }

    override fun playPreviousStation(prepare: suspend (Station) -> Station?): Station? {
        if (_playerState.value.currentStation == null) return null
        val previousStation = playbackBackStack.lastOrNull() ?: return null
        // The history only moves once the station really starts: a start that is overtaken
        // while it is prepared must not lose it.
        playStationFromNavigation(previousStation, prepare) {
            if (playbackBackStack.lastOrNull() === previousStation) playbackBackStack.removeLast()
            _playerState.value.currentStation?.let(playbackForwardStack::addLast)
            while (playbackForwardStack.size > maxPlaybackHistorySize) {
                playbackForwardStack.removeFirst()
            }
        }
        return previousStation
    }

    override fun playNextStation() {
        val currentStation = _playerState.value.currentStation
        val forwardStation = playbackForwardStack.removeLastOrNull()
        if (forwardStation != null) {
            if (currentStation != null) {
                playbackBackStack.addLast(currentStation)
                while (playbackBackStack.size > maxPlaybackHistorySize) {
                    playbackBackStack.removeFirst()
                }
            }
            playStationFromNavigation(forwardStation)
            return
        }

        controllerScope.launch {
            val nextStation = pickNextStationCandidate() ?: return@launch
            rewindAllowed = true
            playStation(
                station = nextStation,
                addCurrentToBackStack = true,
                clearForwardStack = true,
            )
        }
    }

    private suspend fun startPlayback(station: Station) {
        CrashRecorder.step(CrashStep.STATION_CHANGE)
        // Reset the spectrum and start the failover state afresh.
        visualizerTap.reset()
        playbackGeneration++
        streamFailoverJob?.cancel()
        isPermanentPlaybackFailure = false
        currentStreamReachedReady = false
        failedStreamUrls.clear()
        quickRetryCount = 0
        isFirstAttemptAfterReturn = false
        reconnectJob?.cancel()
        bufferingWatchdogJob?.cancel()
        playbackLostRecoveryJob?.cancel()
        restartGuardJob?.cancel()
        reconnectAttempts = 0
        playbackLostRecoveryAttempts = 0
        networkLossObserved = false
        cancelNetworkRetry()
        userPausedPlayback = false
        isStopping = false
        clickRegisteredForCurrentSession = false
        silenceRecoveryUsed = false
        silenceMeter.reset()
        streamTitleSourceSeen = false
        hlsRefreshesWithoutTitleSource = 0
        throttledStreamTitle = null
        throttledStreamTitleJob?.cancel()

        if (blockPlaybackIfMobileDataForbidden(station)) return

        // Another station than the alarm's: an ordinary start.
        if (station.uuid != alarmSoundStationUuid) tryLeaveAlarmSound()
        AlarmSpeakerRoute.onStationStarting(station.uuid)
        val focus = requestAudioFocus()
        if (focus == AudioFocusResult.FAILED) {
            exoPlayer?.let { holdStationPaused(it, station) }
            _playerState.update {
                it.copy(
                    currentStation = station,
                    error = PlayerError.AudioBusy,
                    isPlaying = false,
                    isLoading = false,
                    isBuffering = false,
                )
            }
            return
        }
        // Not before: without audio focus the station that is still running goes on.
        rewind.end()
        recreatePlayerForBufferProfileIfNeeded(station.uuid)

        lastPlaybackResumedAtElapsedMs = null
        // A cover lookup for the previous station's song must not land on this one.
        coverArtFetchJob?.cancel()
        // Nor a held ICY title of the previous station.
        streamTitleHoldJob?.cancel()
        pendingStreamTitle = null
        _playerState.update {
            it.copy(
                currentStation = station,
                error = null,
                isLoading = true,
                isBuffering = true,
                sessionStartedAtElapsedMs = null,
                playedDurationMs = 0L,
                metadata = null,
                notice = null,
            )
        }
        persistLastStation(station)

        val player = getOrCreatePlayer()
        // A reused player: pause and stop had switched the network watch off.
        registerNetworkCallbackIfNeeded()
        ensureForegroundPlaybackServiceRunning()

        if (focus == AudioFocusResult.DELAYED) {
            // Focus will be granted shortly via onAudioFocusChange(GAIN). The player
            // is created (STATE_IDLE) and showing the loading state; the resume path
            // starts the stream once the grant arrives. Keeps the UI in "loading"
            // rather than flipping to an error the user has to recover from manually.
            shouldResumeAfterAudioFocusGain = true
            holdStationPaused(player, station)
            return
        }

        restartStream(player, station, keepQueue = false)
    }

    /**
     * [station] was chosen but may not sound yet (phone call). A player still holding the
     * previous one gets the new stream, paused: whatever resumes it later (focus, notification,
     * car, app) would otherwise play the old station under the new name. It stays prepared, so
     * Media3 keeps the notification and the foreground service through the call.
     */
    private fun holdStationPaused(player: ExoPlayer, station: Station) {
        if (player.mediaItemCount == 0) return
        player.pause()
        val mediaItem = createMediaItemOrNull(station)
        if (mediaItem != null) {
            player.setMediaItem(mediaItem)
        } else {
            // Unusable address: the resume reports it.
            markInternalRestart()
            player.stop()
        }
    }

    private fun persistLastStation(station: Station) {
        controllerScope.launch {
            settingsRepository.setLastStation(
                uuid = station.uuid,
                name = station.name,
                streamUrl = station.streamUrl,
                faviconUrl = station.faviconUrl,
                country = station.country,
            )
        }
    }

    override fun togglePlayPause() {
        exoPlayer?.let { player ->
            // Also pauses while connecting/buffering — the UI
            // shows "pause" in that state too (MainPlaybackButton, mini player).
            val state = _playerState.value
            // FIX 2026-11-01 (Review P2-3): in an error state (recovery exhausted) playWhenReady
            // may still be true — the first tap must restart, not "pause" a silent player.
            val isActive = player.isPlaying ||
                (state.error == null && !userPausedPlayback &&
                    (state.isLoading || state.isBuffering || player.playWhenReady))
            if (isActive) {
                pauseForExternalPlayback(markAsUserPaused = true)
            } else {
                CrashRecorder.step(CrashStep.PLAY)
                if (blockPlaybackIfMobileDataForbidden()) return
                val focus = requestAudioFocus()
                if (focus == AudioFocusResult.FAILED) {
                    _playerState.update {
                        it.copy(
                            error = PlayerError.AudioBusy,
                            isPlaying = false,
                            isLoading = false,
                            isBuffering = false,
                        )
                    }
                    return
                }
                userPausedPlayback = false
                // A manual resume gives every stream a new chance.
                resetFailureStateForManualResume()
                registerNetworkCallbackIfNeeded()
                if (focus == AudioFocusResult.DELAYED) {
                    // Wait for the system to grant focus, then resume — see startPlayback.
                    shouldResumeAfterAudioFocusGain = true
                    _playerState.update { it.copy(error = null, isLoading = true, isBuffering = true) }
                    return
                }
                val currentStation = _playerState.value.currentStation
                if (currentStation != null && (
                        state.error != null ||
                            player.playbackState == Player.STATE_IDLE ||
                            player.playbackState == Player.STATE_ENDED
                        )
                ) {
                    restartStream(player, currentStation)
                } else {
                    player.playWhenReady = true
                    player.play()
                }
            }
        }
    }

    override fun pauseForExternalPlayback() {
        pauseForExternalPlayback(markAsUserPaused = false)
    }

    private fun pauseForExternalPlayback(markAsUserPaused: Boolean) {
        CrashRecorder.step(CrashStep.PAUSE)
        playbackGeneration++
        streamFailoverJob?.cancel()
        shouldResumeAfterAudioFocusGain = false
        val player = exoPlayer ?: return leaveAlarmSound()
        userPausedPlayback = markAsUserPaused
        wasDuckedForAudioFocus = false
        cancelNetworkRetry()
        reconnectJob?.cancel()
        bufferingWatchdogJob?.cancel()
        playbackLostRecoveryJob?.cancel()
        restartGuardJob?.cancel()
        player.playWhenReady = false
        player.pause()
        // Cast, a podcast or the alarm tone takes over, or the car is gone: stop buffering.
        if (!markAsUserPaused) rewind.onPaused(mayBuffer = false)
        // Also when it was not playing yet (then the listener above has nothing to report).
        leaveAlarmSound()
        unregisterNetworkCallbackIfNeeded()
        abandonAudioFocus()
        _playerState.update {
            it.copy(
                isPlaying = false,
                isLoading = false,
                isBuffering = false,
                error = null,
            )
        }
    }

    private fun registerAudioDeviceCallbackIfNeeded() {
        if (audioDeviceCallback != null) return
        val manager = audioManager ?: return
        val callback = object : AudioDeviceCallback() {
            // A new or removed output can change whether the EQ may stay in the chain.
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                equalizerRouteMonitor.onRouteChanged()
                if (addedDevices.any { it.isSink && isExternalOutputType(it.type) }) {
                    updateAlarmVolumeForOutput(OUTPUT_ADDED_SETTLE_MS, disconnected = false)
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                handleAudioOutputDevicesRemoved(removedDevices)
                equalizerRouteMonitor.onRouteChanged()
            }
        }
        // null handler => callbacks are delivered on the main thread, matching the
        // thread the player + controllerScope live on.
        manager.registerAudioDeviceCallback(callback, null)
        audioDeviceCallback = callback
    }

    private fun unregisterAudioDeviceCallbackIfNeeded() {
        val manager = audioManager ?: return
        audioDeviceCallback?.let(manager::unregisterAudioDeviceCallback)
        audioDeviceCallback = null
    }

    /**
     * Pause when the audio route we were playing through physically disappears — the
     * user left the car (Android Auto over USB/wireless, or plain Bluetooth A2DP),
     * unplugged a dock, or pulled a USB/AUX cable. Without this, Android silently
     * re-routes the live stream to the phone's built-in speaker, so the radio keeps
     * blaring a few seconds after you've already walked away.
     *
     * This is the connection-agnostic backstop for the Android-Auto-controller pause in
     * [de.darksoon.radiowave.auto] onDisconnected: that path only fires for Auto
     * *projection* sessions, whereas most "radio in the car" listening is plain
     * Bluetooth where no MediaSession controller is ever involved. ExoPlayer's
     * becoming-noisy handling covers wired/BT in theory but is unreliable for some
     * car/USB routes — so we watch the hardware directly.
     *
     * We only pause once the LAST external output route is gone (no other headset/BT/
     * car device remains) so hopping between two external outputs keeps playing.
     */
    private fun handleAudioOutputDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
        // Headphones that run empty or switch off must not silence the alarm: it goes on over
        // the phone's speaker, whose own volume may be low.
        if (removedDevices.any { it.isSink && isExternalOutputType(it.type) }) {
            updateAlarmVolumeForOutput(OUTPUT_SWITCH_SETTLE_MS, disconnected = true)
            // Some devices take longer to move the sound.
            updateAlarmVolumeForOutput(OUTPUT_ADDED_SETTLE_MS, disconnected = true)
        }
        val player = exoPlayer ?: return
        val wasPlaying = player.playWhenReady || player.isPlaying
        val externalOutputRemoved = removedDevices.any { it.isSink && isExternalOutputType(it.type) }
        if (!shouldPauseOnAudioOutputRemoval(
                wasPlaying = wasPlaying,
                externalOutputRemoved = externalOutputRemoved,
                externalOutputStillConnected = hasConnectedExternalOutput(),
            )
        ) return
        if (isAlarmActive) return
        logDebug("External audio output removed with no external route left — pausing")
        pauseForExternalPlayback()
    }

    /** Android keeps a volume per output: see [AlarmVolumeStore.onOutputChanged]. */
    private fun updateAlarmVolumeForOutput(settleMs: Long, disconnected: Boolean) {
        controllerScope.launch {
            delay(settleMs)
            AlarmVolumeStore.onOutputChanged(context, ringing = isAlarmActive, disconnected = disconnected)
        }
    }

    private fun hasConnectedExternalOutput(): Boolean {
        val manager = audioManager ?: return false
        return manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .any { isExternalOutputType(it.type) }
    }

    private fun isExternalOutputType(type: Int): Boolean = type in EXTERNAL_OUTPUT_DEVICE_TYPES

    /**
     * The EQ stays off while media is routed to
     * a Bluetooth sink: some BT stacks go silent with an effect in the chain
     * (settings_eq_bluetooth_note). API 33+ asks for the actual media route; older devices
     * (or an empty answer) fall back to "any connected output", which is stricter.
     */
    private fun isEqualizerAllowedOnCurrentOutput(): Boolean {
        val manager = audioManager ?: return false
        val routed: List<AudioDeviceInfo>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { manager.getAudioDevicesForAttributes(mediaPlaybackAttributes) }.getOrNull()
        } else {
            null
        }
        val devices = routed?.takeIf { it.isNotEmpty() }
            ?: manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        return devices.none { it.type in BLUETOOTH_OUTPUT_DEVICE_TYPES }
    }

    private fun refreshEqualizerForOutput() {
        equalizerController.setOutputAllowsEffect(isEqualizerAllowedOnCurrentOutput())
    }

    override fun toggleMute() {
        val player = exoPlayer ?: return
        val shouldMute = !_playerState.value.isMuted
        player.volume = if (shouldMute) 0f else 1f
        _playerState.update { it.copy(isMuted = shouldMute) }
    }

    override fun ensureSessionPlayer(): Player = getOrCreatePlayer()

    override fun ensureSessionView(): Player {
        val player = getOrCreatePlayer()
        return sessionView ?: player
    }

    override fun setOnSessionPlayerChangedListener(listener: ((Player) -> Unit)?) {
        onSessionPlayerChanged = listener
    }

    private var onQueueItemSelected: ((String) -> Boolean)? = null

    override fun setOnQueueItemSelectedListener(listener: ((mediaId: String) -> Boolean)?) {
        onQueueItemSelected = listener
    }

    override fun setAutomotivePerformanceModeEnabled(enabled: Boolean) {
        if (isAutomotivePerformanceModeEnabled == enabled) return
        isAutomotivePerformanceModeEnabled = enabled
        // Next/previous become available in the car.
        if (exoPlayer != null) sessionView?.refresh()
        // Apply the new buffer profile in BOTH directions:
        //   - enabling AA: switch from MEDIUM/LARGE to SMALL (low load)
        //   - disabling AA (phone re-connects after AA disconnect): switch back
        // Without this branch the LARGE/MEDIUM-profile player would keep running
        // with the small buffer until the next manual play.
        val currentStation = _playerState.value.currentStation ?: return
        if (!_playerState.value.isPlaying) return
        controllerScope.launch {
            startPlayback(currentStation)
        }
    }

    override fun sessionPlayer(): Player? = exoPlayer

    override fun stop() {
        CrashRecorder.step(CrashStep.STOP)
        playbackGeneration++
        isStopping = true
        streamFailoverJob?.cancel()
        reconnectJob?.cancel()
        bufferingWatchdogJob?.cancel()
        playbackLostRecoveryJob?.cancel()
        restartGuardJob?.cancel()
        coverArtFetchJob?.cancel()
        streamTitleHoldJob?.cancel()
        pendingStreamTitle = null
        throttledStreamTitleJob?.cancel()
        throttledStreamTitle = null
        reconnectAttempts = 0
        playbackLostRecoveryAttempts = 0
        networkLossObserved = false
        cancelNetworkRetry()
        userPausedPlayback = false
        shouldResumeAfterAudioFocusGain = false
        wasDuckedForAudioFocus = false
        lastPlaybackResumedAtElapsedMs = null
        exoPlayer?.stop()
        rewind.end()
        AlarmSpeakerRoute.release()
        leaveAlarmSound()
        playbackBackStack.clear()
        playbackForwardStack.clear()
        unregisterNetworkCallbackIfNeeded()
        stopForegroundPlaybackServiceIfRunning()
        abandonAudioFocus()
        _playerState.update { PlayerState() }
        // The player outlives stop() (it is a singleton), but PlayerState() just reset
        // isMuted to false. Without this the next play() ran silently at volume 0 while
        // the UI showed the speaker as on — and tapping it then muted for real.
        exoPlayer?.volume = 1f
        isStopping = false
    }

    override fun release() {
        isReleased = true
        isStopping = true
        controllerScope.cancel()
        streamFailoverJob?.cancel()
        equalizerRouteMonitor.stop()
        visualizerTap.reset()
        reconnectJob?.cancel()
        bufferingWatchdogJob?.cancel()
        playbackLostRecoveryJob?.cancel()
        restartGuardJob?.cancel()
        coverArtFetchJob?.cancel()
        streamTitleHoldJob?.cancel()
        pendingStreamTitle = null
        throttledStreamTitleJob?.cancel()
        throttledStreamTitle = null
        reconnectAttempts = 0
        playbackLostRecoveryAttempts = 0
        networkLossObserved = false
        cancelNetworkRetry()
        userPausedPlayback = false
        shouldResumeAfterAudioFocusGain = false
        wasDuckedForAudioFocus = false
        lastPlaybackResumedAtElapsedMs = null
        stationPoolJob?.cancel()
        playbackBackStack.clear()
        playbackForwardStack.clear()
        stationPool = emptyList()
        unregisterNetworkCallbackIfNeeded()
        unregisterAudioDeviceCallbackIfNeeded()
        stopForegroundPlaybackServiceIfRunning()
        abandonAudioFocus()
        // Detach listener before release to avoid callbacks during/after teardown.
        exoPlayer?.let { p -> exoPlayerListener?.let { p.removeListener(it) } }
        exoPlayerListener = null
        exoPlayer?.let { p -> analyticsListener?.let { p.removeAnalyticsListener(it) } }
        analyticsListener = null
        silenceMeter.onSilence = null
        silenceMeter.onSoundResumed = null
        equalizerController.release()
        exoPlayer?.release()
        exoPlayer = null
        rewind.end()
        sessionView = null
        CrashRecorder.setPlaying(CrashRecorder.RADIO, false)
        leaveAlarmSound()
        activeBufferProfile = null
        activeBaseBufferProfile = null
        _playerState.update { PlayerState() }
        isStopping = false
    }

    /**
     * Boot the unified Media3 playback service (the same service that serves Android Auto).
     *
     * `MediaSessionService` only goes to the foreground (with the media notification) while a
     * [MediaController] is bound and the player buffers or plays. So bind an in-process
     * controller as soon as playback starts; it is otherwise unused.
     *
     * Deliberately NOT startForegroundService(): that is a promise to Android to call
     * startForeground() within seconds, and nobody can keep it here. A quick pause, a stop, an
     * unusable stream address or audio focus delayed by a phone call mean that Media3 never goes
     * to the foreground, and Android then kills the app ("did not then call
     * Service.startForeground()", crash reports of 1.0.19/1.0.20). A plain start makes no
     * promise. Media3 starts the service as a foreground service itself, together with its
     * startForeground(), once the player really runs.
     */
    private var phoneNotificationController: androidx.media3.session.MediaController? = null
    private var phoneNotificationControllerFuture:
        com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaController>? = null

    private fun ensureForegroundPlaybackServiceRunning() {
        if (isReleased) return
        if (isForegroundServiceRunning) return
        try {
            val componentName = android.content.ComponentName(
                context.packageName,
                UNIFIED_PLAYBACK_SERVICE_CLASS,
            )
            // 1) "Started", so the service survives the app being backgrounded (display off).
            //    A bind-only controller would let the system reclaim it after a few seconds
            //    idle. Refused when the app is in the background: then the service that
            //    asked for this start runs already, or Media3 starts it with the playback.
            CrashRecorder.step(CrashStep.ASK_RADIO_SERVICE)
            runCatching { context.startService(PlaybackServiceIntents.appStart(context)) }
                .onFailure { logWarning("Playback service not started from here: ${it.message}") }

            // 2) Bind a MediaController so Media3 sees a live controller and
            //    publishes the foreground notification via the
            //    DefaultMediaNotificationProvider installed in the service.
            val sessionToken = androidx.media3.session.SessionToken(context, componentName)
            val future = androidx.media3.session.MediaController.Builder(context, sessionToken)
                .buildAsync()
            phoneNotificationControllerFuture = future
            isForegroundServiceRunning = true
            future.addListener({
                try {
                    val controller = future.get()
                    // Guard: if the user stopped or released playback while the
                    // bind was in flight, stopForegroundPlaybackServiceIfRunning
                    // already set isForegroundServiceRunning=false, nulled the
                    // future field and released the future. Also catch rapid
                    // stop→play sequences where a NEW future has replaced this
                    // one — we'd otherwise overwrite the live controller with
                    // this stale one.
                    val isStaleBind = phoneNotificationControllerFuture !== future ||
                        !isForegroundServiceRunning ||
                        isReleased
                    if (isStaleBind) {
                        controller.release()
                    } else {
                        phoneNotificationController = controller
                    }
                } catch (error: Exception) {
                    logWarning("Unable to bind phone media controller: ${error.message}")
                    isForegroundServiceRunning = false
                }
            }, androidx.core.content.ContextCompat.getMainExecutor(context))
        } catch (error: Exception) {
            logWarning("Unable to start playback service: ${error.message}")
        }
    }

    private fun stopForegroundPlaybackServiceIfRunning() {
        if (!isForegroundServiceRunning) return
        try {
            // Release the controller first — Media3 sees "no controllers remain"
            // and demotes the service out of foreground, tearing the notification
            // down. Then explicitly stop the service so the "started" state is also
            // cleared.
            phoneNotificationControllerFuture?.let { future ->
                androidx.media3.session.MediaController.releaseFuture(future)
            }
            phoneNotificationController?.release()
            phoneNotificationController = null
            phoneNotificationControllerFuture = null
            val componentName = android.content.ComponentName(
                context.packageName,
                UNIFIED_PLAYBACK_SERVICE_CLASS,
            )
            context.stopService(android.content.Intent().setComponent(componentName))
        } catch (error: Exception) {
            logWarning("Unable to release phone media controller: ${error.message}")
        } finally {
            isForegroundServiceRunning = false
            isInternalRestartInProgress = false
        }
    }

    /** Low-load mode only: time left until the next metadata update may be applied. */
    private fun metadataThrottleRemainingMs(): Long {
        if (!isLowLoadModeEnabled() || lastMetadataUpdateAtElapsedMs == 0L) return 0L
        val elapsed = SystemClock.elapsedRealtime() - lastMetadataUpdateAtElapsedMs
        return (thermalMetadataUpdateMinIntervalMs - elapsed).coerceAtLeast(0L)
    }

    private fun markMetadataUpdateProcessed() {
        if (isLowLoadModeEnabled()) lastMetadataUpdateAtElapsedMs = SystemClock.elapsedRealtime()
    }

    /**
     * Pure decision for [handleAudioOutputDevicesRemoved], split out so the pause-on-
     * disconnect policy can be unit-tested without fabricating [AudioDeviceInfo]s.
     */
    @VisibleForTesting
    internal fun shouldPauseOnAudioOutputRemoval(
        wasPlaying: Boolean,
        externalOutputRemoved: Boolean,
        externalOutputStillConnected: Boolean,
    ): Boolean = wasPlaying && externalOutputRemoved && !externalOutputStillConnected

    @VisibleForTesting
    internal fun testSetPlayerState(state: PlayerState) {
        _playerState.value = state
    }

    @VisibleForTesting
    internal suspend fun testHandleAudioFocusChange(focusChange: Int) {
        handleAudioFocusChange(focusChange)
    }

    @VisibleForTesting
    internal fun testRequestAudioFocusGranted(): Boolean =
        requestAudioFocus() == AudioFocusResult.GRANTED

    @VisibleForTesting
    internal fun testPlayerVolume(): Float? = exoPlayer?.volume

    @VisibleForTesting
    internal fun testHoldsAudioFocus(): Boolean = holdsAudioFocus

    @VisibleForTesting
    internal fun testIsEqualizerAttached(): Boolean = equalizerController.isAttached

    @VisibleForTesting
    internal fun testStartFakeStreamFailover() {
        streamFailoverJob = controllerScope.launch { delay(60_000L) }
    }

    @VisibleForTesting
    internal fun testSetPlaybackLostRecoveryAttempts(value: Int) {
        playbackLostRecoveryAttempts = value
    }

    @VisibleForTesting
    internal fun testReconnectAttempts(): Int = reconnectAttempts

    @VisibleForTesting
    internal fun testIsNetworkRetryActive(): Boolean = networkRetryJob?.isActive == true

    @VisibleForTesting
    internal fun testHandleDefaultNetworkValidated(validated: Boolean) {
        handleDefaultNetworkValidated(validated)
    }

    @VisibleForTesting
    internal fun testAttemptRecoveryAfterNetworkReturn(force: Boolean) {
        attemptRecoveryAfterNetworkReturn(force)
    }

    @VisibleForTesting
    internal fun testNetworkLossObserved(): Boolean = networkLossObserved

    @VisibleForTesting
    internal fun testHandleDefaultNetworkAvailable(network: Network) {
        handleDefaultNetworkAvailable(network)
    }

    /** An error as ExoPlayer reports it: onPlayerError, then the change to IDLE. */
    @VisibleForTesting
    internal fun testPlayerError(error: PlaybackException) {
        exoPlayerListener?.onPlayerError(error)
        exoPlayerListener?.onPlaybackStateChanged(Player.STATE_IDLE)
    }

    @VisibleForTesting
    internal fun testIsNetworkCallbackRegistered(): Boolean = isNetworkCallbackRegistered

    @VisibleForTesting
    internal fun testIsReconnectPending(): Boolean = reconnectJob?.isActive == true

    @VisibleForTesting
    internal fun testNetworkRetryRounds(): Int = networkRetryRounds

    /** The session wants playback (as before a dead spot), without counting as a user resume. */
    @VisibleForTesting
    internal fun testSetPlaybackWanted(wanted: Boolean = true) {
        val player = exoPlayer ?: return
        isProgrammaticPlayWhenReady = true
        try {
            player.playWhenReady = wanted
        } finally {
            isProgrammaticPlayWhenReady = false
        }
    }

    @VisibleForTesting
    internal fun testPlaybackLostRecoveryAttempts(): Int = playbackLostRecoveryAttempts

    @VisibleForTesting
    internal fun testPublishBuffering(playbackState: Int) = publishBuffering(playbackState)

    @VisibleForTesting
    internal fun testScheduleReconnect(
        station: Station,
        delayOverrideMs: Long? = null,
        countAttempt: Boolean = true,
    ) {
        scheduleReconnect(
            station = station,
            delayOverrideMs = delayOverrideMs,
            countAttempt = countAttempt,
        )
    }

    @VisibleForTesting
    internal fun testTriggerPlaybackLostRecovery(station: Station, reason: String) {
        triggerPlaybackLostRecovery(station, reason)
    }

    @VisibleForTesting
    internal fun testStartBufferingWatchdog(player: ExoPlayer) {
        startBufferingWatchdog(player)
    }

    @VisibleForTesting
    internal fun testOnInStreamMetadata(metadata: Metadata) {
        onInStreamMetadata(metadata)
    }

    @VisibleForTesting
    internal fun testSelectedBufferProfile(stationUuid: String?): String = getSelectedBufferProfile(stationUuid)

    @VisibleForTesting
    internal fun testHandleStreamSilence(player: Player, stale: Boolean = false) {
        handleStreamSilence(silenceMeter.generation - if (stale) 1 else 0, player)
    }

    @VisibleForTesting
    internal fun testIsStreamFailoverActive(): Boolean = streamFailoverJob?.isActive == true

    @VisibleForTesting
    internal fun testCancelStreamFailover() {
        streamFailoverJob?.cancel()
    }

    @VisibleForTesting
    internal fun testUseHlsPlaylistTitle(playlist: HlsMediaPlaylist, positionMs: Long) {
        useHlsPlaylistTitle(playlist, positionMs)
    }

    @VisibleForTesting
    internal fun testSetLowLoadMode(enabled: Boolean) {
        isAutomotivePerformanceModeEnabled = enabled
    }

    @VisibleForTesting
    internal fun testOfferStreamTitle(rawTitle: String) {
        onStreamTitleCandidate(rawTitle)
    }

    private fun logDebug(message: String) {
        if (isDebuggableApp) {
            Log.d(APP_LOG_TAG, message)
        }
    }

    private fun logWarning(message: String) {
        if (isDebuggableApp) {
            Log.w(APP_LOG_TAG, message)
        }
    }

    private fun logError(message: String, throwable: Throwable? = null) {
        if (!isDebuggableApp) return
        if (throwable == null) {
            Log.e(APP_LOG_TAG, message)
        } else {
            Log.e(APP_LOG_TAG, message, throwable)
        }
    }

    private companion object {
        const val APP_LOG_TAG = "RadioWave"

        /** The slow retry counts rounds; connection attempts make it a little longer. */
        const val NETWORK_RETRY_GRACE_MS = 5 * 60_000L

        const val MAX_STREAM_TITLE_LENGTH = 500

        /** Android switches to the speaker a moment after it reports the removed device. */
        const val OUTPUT_SWITCH_SETTLE_MS = 500L

        /** Until the sound (and its volume) has moved to a newly connected device. */
        const val OUTPUT_ADDED_SETTLE_MS = 2_000L

        /** Media ids in Android Auto's queue: this, then the station's uuid. */
        const val QUEUE_ID_PREFIX = "station:"

        /** Until the player has switched from the alarm to the media sound. */
        const val ALARM_SOUND_SETTLE_MS = 500L

        /** Shorter interruptions go on seamlessly from the buffer. */
        const val RECONNECT_LIVE_AFTER_SILENCE_MS = 10_000L

        /**
         * Output [AudioDeviceInfo] types that represent an *external* audio route the
         * user is likely listening through away from the phone speaker — car, BT,
         * dock, wired, USB. When the last of these disappears we pause instead of
         * letting Android fall back to the built-in speaker. Newer constants (BLE/BUS)
         * are inlined at compile time and simply never match on older devices.
         */
        val EXTERNAL_OUTPUT_DEVICE_TYPES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_DOCK,
            AudioDeviceInfo.TYPE_AUX_LINE,
            AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_HDMI,
            AudioDeviceInfo.TYPE_HDMI_ARC,
            AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST,
            AudioDeviceInfo.TYPE_BUS,
        )
        const val thermalMetadataUpdateMinIntervalMs = 2_500L
        const val HLS_EXTINF_GRACE_REFRESHES = 2

        /** Bluetooth outputs on which the EQ stays off. */
        val BLUETOOTH_OUTPUT_DEVICE_TYPES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST,
        )

        const val EQUALIZER_ROUTE_CHECK_INTERVAL_MS = 3_000L
        // Bluetooth shows up as a device before media is routed to it.
        const val EQUALIZER_ROUTE_SETTLE_DELAY_MS = 1_000L
        // Resolved by class name so core-player doesn't depend on the auto module.
        // The unified Media3 MediaLibraryService lives in the auto module today;
        // a rename/move to a core-player-resident class is a follow-up.
        const val UNIFIED_PLAYBACK_SERVICE_CLASS = "de.darksoon.radiowave.auto.RadioWaveAutoService"
    }
}

private data class BufferDurations(
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForPlaybackAfterRebufferMs: Int,
)

@UnstableApi
private class RadioLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy() {

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val exception = loadErrorInfo.exception
        val errorCount = loadErrorInfo.errorCount

        // No load retries for any client error except
        // 408 Request Timeout / 429 Too Many Requests (was: only 404 and 410).
        if (exception is HttpDataSource.InvalidResponseCodeException &&
            exception.responseCode in 400..499 &&
            exception.responseCode != 408 &&
            exception.responseCode != 429
        ) {
            return C.TIME_UNSET
        }

        val baseDelayMs = min(1_000L * errorCount, 8_000L)
        return baseDelayMs
    }

    override fun getMinimumLoadableRetryCount(dataType: Int): Int {
        return 3
    }
}


private const val NAVIGATION_DUCK_VOLUME = 0.25f

// FIX 2026-12-14 (Funkloch): see createPlayer and startBufferingWatchdog.
internal const val STREAM_CONNECT_TIMEOUT_MS = 8_000
internal const val STREAM_READ_TIMEOUT_MS = 12_000
private const val MIN_BUFFER_PROGRESS_MS = 500L
// Connect + read timeout: the first check after a fresh prepare waits at least this long.
internal const val STARTUP_STALL_GRACE_MS = 20_000L

// First attempt after the network returned; good connections took up to 7 s on the road.
internal const val RETURN_STALL_GRACE_MS = 10_000L
private val IO_ERROR_CODES = 2000..2999

/**
 * An error the stream won't recover from by itself:
 * an HTTP client error (4xx except 408/429) anywhere in the first 12 causes, or a file-not-found,
 * content-type, container or decoder error.
 */
@UnstableApi
internal fun isPermanentStreamError(
    error: PlaybackException,
    streamWasReady: Boolean = false,
): Boolean {
    var cause: Throwable? = error
    repeat(12) {
        val current = cause ?: return@repeat
        if (current is HttpDataSource.InvalidResponseCodeException) {
            val code = current.responseCode
            return code in 400..499 && code != 408 && code != 429
        }
        cause = current.cause.takeUnless { it === current }
    }
    // FIX 2026-11-01 (Review P2-2): live Icecast/Shoutcast streams produce occasional
    // malformed-container / decode errors mid-stream (server hiccup, metadata glitch). Once
    // this URL has played, those are retried like network errors.
    if (streamWasReady && error.errorCode in TRANSIENT_AFTER_READY_ERROR_CODES) return false
    return error.errorCode in PERMANENT_ERROR_CODES
}

private val TRANSIENT_AFTER_READY_ERROR_CODES = setOf(
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
)

private val PERMANENT_ERROR_CODES = setOf(
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
)

/**
 * Candidate choice: a stream of the same station ([streamsOfSameStation]), not custom, not yet failed, never a
 * scheme downgrade, at most the original bitrate; https first, then highest bitrate.
 */
internal fun selectFailoverStream(
    station: Station,
    variants: List<Station>,
    failedStreamUrls: Set<String>,
    isUnreliable: (String) -> Boolean = { false },
    reliabilityScore: (String) -> Double = { 0.5 },
): Station? {
    if (station.isCustom || station.uuid.startsWith("custom-")) return null
    if (station.name.isBlank()) return null
    val originalIsHttps = station.streamUrl.startsWith("https://", ignoreCase = true)
    val originalBitrate = station.bitrate ?: 0
    return streamsOfSameStation(station, variants).asSequence()
        .filter { !it.isCustom }
        .filter { it.streamUrl != station.streamUrl && it.streamUrl !in failedStreamUrls }
        .filter { candidate ->
            val uri = runCatching { java.net.URI(candidate.streamUrl) }.getOrNull()
            uri?.host != null && (
                uri.scheme.equals("https", ignoreCase = true) ||
                    (!originalIsHttps && uri.scheme.equals("http", ignoreCase = true))
                )
        }
        .distinctBy { it.streamUrl }
        .filter { candidate ->
            val bitrate = candidate.bitrate ?: 0
            originalBitrate <= 0 || bitrate in 1..originalBitrate
        }
        .sortedWith(
            // Streams that failed far more often than they worked on this device go last.
            compareBy<Station> { isUnreliable(it.streamUrl) }
                .thenByDescending { it.streamUrl.startsWith("https://", ignoreCase = true) }
                .thenByDescending { it.bitrate ?: 0 }
                .thenByDescending { reliabilityScore(it.streamUrl) },
        )
        .firstOrNull()
}

/**
 * Buffer profile for a start. Low-load mode (Android Auto, thermal) always keeps SMALL — no
 * boost there, so zapping in the car never rebuilds the player. Otherwise the timeshift
 * guard keeps LARGE, and a station that ran dry repeatedly ([stationBoosted]) gets LARGE;
 * the user's own choice only ever raises that, never lowers it.
 */
internal fun selectBufferProfile(
    userProfile: String,
    lowLoadMode: Boolean,
    timeshiftGuard: Boolean,
    stationBoosted: Boolean,
): String {
    val base = when {
        lowLoadMode -> AppSettings.BUFFER_SMALL
        timeshiftGuard -> AppSettings.BUFFER_LARGE
        userProfile in KNOWN_BUFFER_PROFILES -> userProfile
        else -> AppSettings.BUFFER_MEDIUM
    }
    return if (stationBoosted && !lowLoadMode) AppSettings.BUFFER_LARGE else base
}

/**
 * A rebuffer counts towards the adaptive buffer only with validated internet and not in the
 * settling time after a network change ([REBUFFER_IGNORE_AFTER_NETWORK_CHANGE_MS]) or a
 * resume from pause ([REBUFFER_IGNORE_AFTER_RESUME_MS]) — those stalls are expected.
 */
internal fun shouldCountRebuffer(
    nowMs: Long,
    lastNetworkChangeMs: Long,
    lastResumeMs: Long,
    networkValidated: Boolean?,
): Boolean {
    if (networkValidated != true) return false
    if (lastNetworkChangeMs > 0L && nowMs - lastNetworkChangeMs < REBUFFER_IGNORE_AFTER_NETWORK_CHANGE_MS) return false
    if (lastResumeMs > 0L && nowMs - lastResumeMs < REBUFFER_IGNORE_AFTER_RESUME_MS) return false
    return true
}

internal const val REBUFFER_IGNORE_AFTER_NETWORK_CHANGE_MS = 30_000L
internal const val REBUFFER_IGNORE_AFTER_RESUME_MS = 10_000L

/** Only a failed start with working internet says something about the stream URL. */
internal fun shouldRecordStartFailure(
    streamReachedReady: Boolean,
    networkValidated: Boolean?,
    silent: Boolean,
): Boolean = !streamReachedReady && !silent && networkValidated != false

private val KNOWN_BUFFER_PROFILES =
    setOf(AppSettings.BUFFER_SMALL, AppSettings.BUFFER_MEDIUM, AppSettings.BUFFER_LARGE)

internal enum class SilenceAction { IGNORE, SWITCH_STREAM, NOTICE }

/**
 * What to do about a reported silent phase. Only a stream that really plays counts: not
 * while paused, stopping, muted or ducked by the user/system, and not while another
 * recovery is busy. The first silent phase of a session switches the stream, every later
 * one only shows a notice.
 */
internal fun decideSilenceAction(
    isPlaying: Boolean,
    playWhenReady: Boolean,
    userPaused: Boolean,
    stopping: Boolean,
    muted: Boolean,
    ducked: Boolean,
    recoveryBusy: Boolean,
    recoveryAlreadyUsed: Boolean,
): SilenceAction = when {
    !isPlaying || !playWhenReady || userPaused || stopping -> SilenceAction.IGNORE
    muted || ducked || recoveryBusy -> SilenceAction.IGNORE
    recoveryAlreadyUsed -> SilenceAction.NOTICE
    else -> SilenceAction.SWITCH_STREAM
}
