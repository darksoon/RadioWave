// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.car.app.connection.CarConnection
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MediaItem.RequestMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ConnectionResult
import androidx.media3.session.SessionError
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import dagger.hilt.android.AndroidEntryPoint
import de.darksoon.radiowave.core.data.crash.CrashRecorder
import de.darksoon.radiowave.core.data.crash.CrashStep
import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.RecentRepository
import de.darksoon.radiowave.core.data.repository.SaveSongResult
import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.data.voice.VoiceSearchResolver
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.FavoriteFolder
import de.darksoon.radiowave.core.model.GroupedFavorites
import de.darksoon.radiowave.core.model.Genre
import de.darksoon.radiowave.core.model.search.SuggestionPolicy
import de.darksoon.radiowave.core.model.voice.StationNameMatcher
import de.darksoon.radiowave.core.model.voice.StationNameNormalizer
import de.darksoon.radiowave.core.model.voice.VoiceSearchRequest
import de.darksoon.radiowave.core.model.voice.VoiceStationRanker
import de.darksoon.radiowave.core.player.ForegroundObligation
import de.darksoon.radiowave.core.player.PlaybackServiceIntents
import de.darksoon.radiowave.core.player.PlayerController
import de.darksoon.radiowave.core.player.RadioPlayerManager
import de.darksoon.radiowave.core.player.StreamQualityResolver
import de.darksoon.radiowave.core.player.preload.DeviceConditions
import de.darksoon.radiowave.core.player.preload.StationPreloader
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.coordination.PlaybackSource
import de.darksoon.radiowave.core.podcast.data.EpisodeQueue
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.model.Episode
import de.darksoon.radiowave.core.podcast.model.Podcast
import de.darksoon.radiowave.core.podcast.model.QueuedEpisode
import de.darksoon.radiowave.core.podcast.playback.PodcastPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.Normalizer
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
@UnstableApi
class RadioWaveAutoService : MediaLibraryService() {

    @Inject
    lateinit var playerController: PlayerController

    @Inject
    lateinit var stationRepository: StationRepository

    @Inject
    lateinit var favoriteRepository: FavoriteRepository

    @Inject
    lateinit var recentRepository: RecentRepository

    @Inject
    lateinit var savedTracksRepository: SavedTracksRepository

    @Inject
    lateinit var streamQualityResolver: StreamQualityResolver

    @Inject
    lateinit var settingsRepository: de.darksoon.radiowave.core.data.repository.SettingsRepository

    @Inject
    lateinit var radioPlayerManager: RadioPlayerManager

    @Inject
    lateinit var voiceSearchResolver: VoiceSearchResolver

    @Inject
    lateinit var stationPreloader: StationPreloader

    @Inject
    lateinit var deviceConditions: DeviceConditions

    // Voice results wait here until Media3 reports a play command (prepare vs. play from search).
    private val voiceStartGate = VoiceStartGate()

    // Opt-in "preload neighbouring stations" (Settings → Network). Lives with the service,
    // i.e. exactly as long as playback can run; stopped in onDestroy.
    private val neighborPreloadScheduler by lazy {
        NeighborPreloadScheduler(
            scope = serviceScope,
            playerState = playerController.playerState,
            settings = settingsState,
            deviceStates = deviceConditions.states(),
            queueFor = ::neighborQueueFor,
            warmup = stationPreloader,
            log = ::logInfo,
        )
    }
    // Podcasts in Android Auto and resume with a media button: see presentPodcast().
    @Inject
    lateinit var podcastPlayer: PodcastPlayer

    @Inject
    lateinit var podcastRepository: PodcastRepository

    @Inject
    lateinit var episodeQueue: EpisodeQueue

    @Inject
    lateinit var playbackCoordinator: PlaybackCoordinator

    // Home-screen widget taps start this service directly (see WidgetPlaybackRequests).
    private val widgetPlaybackRequests by lazy {
        WidgetPlaybackRequests(
            service = this,
            scope = serviceScope,
            radioPlayerManager = radioPlayerManager,
            playerController = playerController,
            favoriteRepository = favoriteRepository,
            settingsRepository = settingsRepository,
            lastStation = ::resumeStationFromSettings,
            isAutomotiveSession = { automotiveSessionActive },
            notificationChannelId = NOTIFICATION_CHANNEL_ID,
            notificationId = NOTIFICATION_ID,
            onForegroundEntered = ::onForegroundEntered,
        )
    }

    private val radioAlarmRequests by lazy {
        RadioAlarmRequests(
            service = this,
            scope = serviceScope,
            widgetRequests = widgetPlaybackRequests,
            radioPlayerManager = radioPlayerManager,
            playerController = playerController,
            favoriteRepository = favoriteRepository,
            settingsRepository = settingsRepository,
            lastStation = ::resumeStationFromSettings,
            isAutomotiveSession = { automotiveSessionActive },
        )
    }

    private val settingsState by lazy {
        settingsRepository.data.stateIn(
            scope = serviceScope,
            started = kotlinx.coroutines.flow.SharingStarted.Eagerly,
            // Synchronous read so notification buttons + auto-resume use the
            // user's saved values from the very first frame.
            initialValue = settingsRepository.initialSnapshotBlocking(),
        )
    }

    private val isDebuggable: Boolean by lazy {
        (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // Cancellation-token pattern: newest startStationPlayback call wins.
    // When a new call arrives, the previous job is cancelled so it can never
    // overwrite the user's intent after a delay.
    private var activePlaybackStartJob: Job? = null
    // Watches a media-button cold start (see handleMediaButtonStart).
    private var mediaButtonStartWatchdog: Job? = null
    // True until the first start command after onCreate(): only that one can be the
    // receiver's startForegroundService(). Later ACTION_MEDIA_BUTTON intents come from
    // Media3's own notification buttons and must not be touched.
    private var awaitingFirstStartCommand = true
    // Bounded caches so they can't grow without limit over a long-lived MediaLibraryService.
    // Only get/put are used (no iteration), so a synchronized LinkedHashMap is thread-safe for
    // all access here; oldest-inserted entries are evicted once the cap is exceeded.
    private val stationCache: MutableMap<String, Station> = boundedCache(maxSize = 1500)
    private val searchCache: MutableMap<String, List<Station>> = boundedCache(maxSize = 64)
    private var lastAutoResumeAttemptAtMs = 0L
    private var mediaLibrarySession: MediaLibrarySession? = null
    private var currentAutoQueue: List<Station> = emptyList()
    // Radio or podcast player in the session — see presentPodcast(). Main thread only.
    private var playerSwitch: SessionPlayerSwitch<Player>? = null
    private val podcastPresented: Boolean get() = playerSwitch?.podcastPresented == true
    /** Something is up next: an episode gets the button "Next episode". Main thread only. */
    private var episodeUpNext = false
    // Media key after process death: only one of the two cold-start paths starts the episode.
    private val episodeStartGate = StartGate(SystemClock::elapsedRealtime, EPISODE_START_GATE_MS)
    private val playbackStartListener = PlaybackCoordinator.StartListener { source ->
        when (source) {
            // Any radio start (app, widget, alarm, car) brings the radio back into the session.
            // Posted: this runs inside the radio's own start (audio focus request).
            PlaybackSource.RADIO -> serviceScope.launch(Dispatchers.Main) { presentRadio() }
            // An episode started on the phone while the car is connected shows in the car.
            PlaybackSource.PODCAST -> if (automotiveSessionActive) presentPodcast()
        }
    }
    // True while at least one Android Auto / Automotive controller is connected.
    // Used to distinguish "user left the car" (pause playback) from an ordinary
    // phone-side controller disconnect during normal phone playback (do nothing).
    private var automotiveSessionActive = false
        set(value) {
            if (field != value) {
                CrashRecorder.step(if (value) CrashStep.AUTO_CONNECTED else CrashStep.AUTO_DISCONNECTED)
            }
            field = value
        }
    // The song that is on and whether it is saved, for the bookmark button. Main thread only.
    private var songBookmark: SongBookmark? = null
    private val songBookmarkGuard = SongBookmarkDoubleTapGuard(SystemClock::elapsedRealtime)
    private val mediaButtonsGate = MediaButtonsGate(
        playerState = { playerController.playerState.value },
        startPending = ::isExternalStartPending,
        carConnected = { automotiveSessionActive },
        notificationShowing = ::isMediaNotificationShowing,
        refresh = ::refreshMediaButtons,
        recheckLater = ::recheckMediaButtonsLater,
    )
    private var mediaButtonsRecheck: Job? = null
    private val foregroundStartGuard = ForegroundStartGuard(
        scope = serviceScope,
        nowMs = SystemClock::elapsedRealtime,
        starting = {
            val state = playerController.playerState.value
            isExternalStartPending() || state.isLoading || state.isBuffering
        },
        notificationShowing = ::isMediaNotificationShowing,
        requestUpdate = { triggerNotificationUpdate() },
        leaveForeground = {
            androidx.core.app.ServiceCompat.stopForeground(this, androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        },
    )
    // The car's own "play" right after connecting only resumes with autoplay enabled (MA-1).
    private val carConnectPlayGuard = CarConnectPlayGuard(SystemClock::elapsedRealtime)
    // elapsedRealtime of the last disconnect-triggered pause — see onDisconnected and
    // tryAutoResumeOnConnect's DISCONNECT_RESUME_GUARD_MS check.
    private var lastDisconnectPauseAtMs = 0L
    // Authoritative OS-level "is the phone projecting to a car" signal. The
    // controller-disconnect heuristic in onDisconnected has a hole with WIRELESS
    // Android Auto: after the user leaves the car, the phone can keep the BT/AA
    // link alive for several seconds — neither onDisconnected nor
    // audio-becoming-noisy fire until the radio link actually drops, so playback
    // sporadically kept running on the phone (reported 2026-07-17). CarConnection's
    // projection state ends with the head-unit session itself, independent of the
    // lingering radio link.
    private var carConnectionTypeLiveData: androidx.lifecycle.LiveData<Int>? = null
    private var lastCarConnectionType = CarConnection.CONNECTION_TYPE_NOT_CONNECTED
    private val carConnectionObserver = androidx.lifecycle.Observer<Int> { type ->
        val previous = lastCarConnectionType
        lastCarConnectionType = type
        if (previous == CarConnection.CONNECTION_TYPE_NOT_CONNECTED &&
            type != CarConnection.CONNECTION_TYPE_NOT_CONNECTED
        ) {
            carConnectPlayGuard.onCarConnected()
        }
        if (previous != CarConnection.CONNECTION_TYPE_NOT_CONNECTED &&
            type == CarConnection.CONNECTION_TYPE_NOT_CONNECTED
        ) {
            onCarProjectionEnded()
        }
    }

    /** The last thing Media3 wanted; only changes are a step in a crash report. */
    private var media3WantsForeground: Boolean? = null

    override fun onCreate() {
        CrashRecorder.step(CrashStep.RADIO_SERVICE_CREATED)
        super.onCreate()
        // Unified Media3 service for BOTH phone notification AND Android Auto.
        // We no longer pre-disable a phone-side notification because Media3's own
        // notification provider (installed below) is the single source of truth.
        // Automotive performance mode is no longer toggled here unconditionally;
        // instead, [onPostConnect] turns it on only when a true Auto package
        // connects, and [onDisconnected] turns it back off when the last one leaves.
        val player = playerController.ensureSessionView()
        val callback = RadioWaveLibraryCallback()
        mediaLibrarySession = MediaLibrarySession.Builder(this, player, callback).build().also { session ->
            session.setSessionExtras(buildAutoSessionExtras())
        }
        // Re-bind the session whenever the player is rebuilt (buffer-profile / thermal /
        // automotive-mode changes release and recreate the ExoPlayer). Only performPlaybackStart
        // used to call setPlayer, so phone-side re-play after a settings change and the
        // automotive-toggle-while-playing path left the session bound to a released player.
        playerController.setOnSessionPlayerChangedListener { newPlayer ->
            // While an episode is shown, the rebuilt radio player is picked up by presentRadio().
            if (!podcastPresented) mediaLibrarySession?.setPlayer(newPlayer)
        }
        // An entry picked in the car's queue list: start it like any other station, so the app
        // shows what is heard.
        playerController.setOnQueueItemSelectedListener { mediaId ->
            val station = currentAutoQueue.firstOrNull { "$STATION_PREFIX${it.uuid}" == mediaId }
            if (station != null) startStationPlayback(station)
            station != null
        }
        neighborPreloadScheduler.start()
        playerSwitch = SessionPlayerSwitch(
            podcast = object : HostablePodcastPlayer<Player> {
                override fun player(): Player = podcastPlayer.sessionPlayer()
                override fun attach() = podcastPlayer.attachToExternalSession()
                override fun detach() = podcastPlayer.detachFromExternalSession()
                override fun pause() = podcastPlayer.pause()
                override fun saveProgress() = podcastPlayer.saveProgress()
            },
            radioPlayer = { playerController.ensureSessionView() },
            setSessionPlayer = { player -> mediaLibrarySession?.setPlayer(player) },
            onSwitched = ::refreshConnectedAutoControllers,
        )
        playbackCoordinator.addStartListener(playbackStartListener)
        observePodcastWhileShown()
        observeEpisodeQueue()
        // Observe the OS-level car-projection state — see carConnectionObserver.
        // observeForever is correct here (Service has no LifecycleOwner); removed in
        // onDestroy. onCreate runs on the main thread, as LiveData requires.
        carConnectionTypeLiveData = CarConnection(this).type.also {
            it.observeForever(carConnectionObserver)
        }
        // Media3 builds and updates the foreground notification via this provider
        // — replaces the deleted legacy PlaybackForegroundService completely.
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelId(NOTIFICATION_CHANNEL_ID)
                .setChannelName(de.darksoon.radiowave.core.player.R.string.notification_channel_name)
                .setNotificationId(NOTIFICATION_ID)
                .build()
        )
        if (isDebuggable) {
            ForegroundDebug.property(ForegroundDebug.PROPERTY_TIMEOUT_MS)?.toLongOrNull()?.let { timeoutMs ->
                setForegroundServiceTimeoutMs(timeoutMs)
                ForegroundDebug.log("Media3 foreground timeout: $timeoutMs ms")
            }
        }
        // Push live setting changes into the phone notification buttons —
        // only re-emit when the notificationShow* flags actually change,
        // to avoid IPC churn on unrelated toggles like buffer profile.
        serviceScope.launch {
            settingsState
                .map { s ->
                    NotificationButtonFlags(
                        s.notificationShowPlayPause,
                        s.notificationShowStop,
                        s.notificationShowPrevious,
                        s.notificationShowNext,
                        s.notificationShowSaveSong,
                    )
                }
                .distinctUntilChanged()
                // The first value is what onPostConnect gives every controller anyway.
                .drop(1)
                .collect { mediaButtonsGate.request() }
        }
        serviceScope.launch {
            playerController.playerState
                .distinctUntilChanged { old, new ->
                    old.isPlaying == new.isPlaying &&
                        old.isLoading == new.isLoading &&
                        old.isBuffering == new.isBuffering &&
                        old.error == new.error &&
                        old.currentStation?.uuid == new.currentStation?.uuid
                }
                .collect { mediaButtonsGate.onPlayerStateChanged() }
        }
        observeSongBookmark()
    }

    /** Our own startForeground() for a start from outside succeeded; Media3 follows later. */
    private fun onForegroundEntered(leaveIfUnused: Boolean) {
        val provoke = if (isDebuggable) ForegroundDebug.property(ForegroundDebug.PROPERTY_PROVOKE) else null
        if (provoke != ForegroundDebug.PROVOKE_UNGUARDED) foregroundStartGuard.begin(leaveIfUnused)
        if (provoke != null) triggerNotificationUpdate()
    }

    /**
     * The one place all of Media3's notification updates pass, and with them its decision to
     * leave the foreground: see [ForegroundStartGuard].
     */
    override fun onUpdateNotificationAsync(
        session: MediaSession,
        startInForegroundRequired: Boolean,
    ): ListenableFuture<Void?> {
        val allowed = foregroundStartGuard.allowUpdate(startInForegroundRequired)
        if (isDebuggable) {
            val player = session.player
            ForegroundDebug.log(
                "update foreground=$startInForegroundRequired ${if (allowed) "passed" else "held back"} " +
                    "playWhenReady=${player.playWhenReady} state=${player.playbackState} by ${ForegroundDebug.callers()}",
            )
        }
        if (!allowed) return Futures.immediateVoidFuture()
        if (media3WantsForeground != startInForegroundRequired) {
            media3WantsForeground = startInForegroundRequired
            CrashRecorder.step(
                if (startInForegroundRequired) {
                    CrashStep.RADIO_MEDIA3_WANTS_FOREGROUND
                } else {
                    CrashStep.RADIO_MEDIA3_WANTS_BACKGROUND
                },
            )
        }
        return super.onUpdateNotificationAsync(session, startInForegroundRequired)
    }

    /** Keeps the bookmark button on the current song; also after saving or removing it in the app. */
    private fun observeSongBookmark() {
        // Null while the list can't be read; it comes back by itself once it can.
        val readableSavedTracks = savedTracksRepository.results.map { it.getOrNull() }
        serviceScope.launch {
            SongBookmark.changes(playerController.playerState, readableSavedTracks).collect { bookmark ->
                if (bookmark == songBookmark) return@collect
                songBookmark = bookmark
                // Hidden (episode shown, or switched off and no car): the buttons are the same.
                if (!podcastPresented && showsSongBookmark(settingsState.value)) mediaButtonsGate.request()
            }
        }
    }

    /**
     * Android Auto always offers the bookmark, the notification unless switched off. While a car is
     * connected both show it: Android Auto reads the buttons of the system media session, and
     * those are the notification's.
     */
    private fun showsSongBookmark(
        settings: de.darksoon.radiowave.core.data.repository.AppSettingsState,
    ): Boolean = automotiveSessionActive || settings.notificationShowSaveSong

    /** The car came or went: only matters if a button is switched off for the notification. */
    private fun refreshButtonsForCar() {
        if (podcastPresented) return
        val settings = settingsState.value
        val sameSkipButtons = settings.notificationShowPrevious && settings.notificationShowNext
        if (sameSkipButtons && (songBookmark == null || settings.notificationShowSaveSong)) return
        mediaButtonsGate.request()
    }

    private fun isExternalStartPending(): Boolean =
        widgetPlaybackRequests.isActive ||
            radioAlarmRequests.isActive ||
            mediaButtonStartWatchdog?.isActive == true ||
            activePlaybackStartJob?.isActive == true

    private fun recheckMediaButtonsLater() {
        mediaButtonsRecheck?.cancel()
        mediaButtonsRecheck = serviceScope.launch {
            delay(MEDIA_BUTTONS_SETTLE_MS)
            mediaButtonsGate.recheck()
        }
    }

    /** Is our media notification there, or has the user swiped it away? */
    private fun isMediaNotificationShowing(): Boolean = runCatching {
        getSystemService(android.app.NotificationManager::class.java)
            ?.activeNotifications
            ?.any { it.id == NOTIFICATION_ID } == true
    }.getOrDefault(false)

    /** Only through [mediaButtonsGate], see there. */
    private fun refreshMediaButtons() {
        val session = mediaLibrarySession ?: return
        val settings = settingsState.value
        session.connectedControllers.forEach { controller ->
            session.setMediaButtonPreferences(controller, mediaButtonsFor(controller, settings))
        }
    }

    /** The bookmark stays empty; say why: on the phone as a toast, in the car as a session message. */
    private fun showSavedSongsFull() {
        val message = getString(R.string.auto_saved_songs_full, SavedTracksRepository.MAX_TRACKS)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        if (!automotiveSessionActive) return
        runCatching { mediaLibrarySession?.sendError(SessionError(SessionError.ERROR_INVALID_STATE, message)) }
            .onFailure { Log.w(LOG_TAG, "Could not send the saved songs message", it) }
    }

    /** Bookmark tapped: saves the button's song or removes it again, see [SongBookmarkTap]. */
    private suspend fun onSongBookmarkTapped(args: Bundle, commandExtras: Bundle): Int {
        val tap = SongBookmarkTap.from(args)
            ?: SongBookmarkTap.from(commandExtras)
            // Controller without extras support: the song that is on now.
            ?: songBookmark?.takeUnless { podcastPresented }?.let(SongBookmarkTap::on)
            ?: return SessionResult.RESULT_ERROR_NOT_SUPPORTED
        if (!songBookmarkGuard.accept(tap)) return SessionResult.RESULT_SUCCESS
        return try {
            if (!tap.save) {
                savedTracksRepository.remove(tap.song.id)
            } else if (savedTracksRepository.save(tap.song.title, tap.song.artist, tap.song.stationName) == SaveSongResult.LIST_FULL) {
                showSavedSongsFull()
                return SessionError.ERROR_INVALID_STATE
            }
            SessionResult.RESULT_SUCCESS
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Could not change the saved songs", e)
            SessionError.ERROR_IO
        }
    }

    /**
     * The car projection session ended (ignition off / user left) per the OS — pause
     * even if the AA controller is still nominally connected over a lingering
     * wireless link. Mirrors the onDisconnected teardown; the shared
     * [automotiveSessionActive] flag makes the two paths idempotent against each
     * other (whichever fires first wins, the second is a no-op).
     */
    private fun onCarProjectionEnded() {
        CrashRecorder.step(CrashStep.AUTO_PROJECTION_ENDED)
        carConnectPlayGuard.onCarDisconnected()
        if (!automotiveSessionActive) return
        automotiveSessionActive = false
        refreshButtonsForCar()
        playerController.pauseForExternalPlayback()
        podcastPlayer.pause()
        playerController.setAutomotivePerformanceModeEnabled(false)
        lastDisconnectPauseAtMs = SystemClock.elapsedRealtime()
        logInfo("Car projection ended — paused playback (CarConnection)")
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? {
        // Auto-resume is triggered from onPostConnect (not here) so that automotive
        // performance mode is applied first and the connection is fully established
        // before we request audio focus — see RadioWaveLibraryCallback.onPostConnect.
        return mediaLibrarySession
    }

    private fun startStep(intent: android.content.Intent?): CrashStep = when {
        intent == null -> CrashStep.RADIO_SERVICE_START_SYSTEM
        intent.action == PlaybackServiceIntents.ACTION_APP_START -> CrashStep.RADIO_SERVICE_START_APP
        intent.action == android.content.Intent.ACTION_MEDIA_BUTTON -> CrashStep.RADIO_SERVICE_START_MEDIA_BUTTON
        radioAlarmRequests.isAlarmRequest(intent) -> CrashStep.RADIO_SERVICE_START_ALARM
        widgetPlaybackRequests.isWidgetRequest(intent) -> CrashStep.RADIO_SERVICE_START_WIDGET
        else -> CrashStep.RADIO_SERVICE_START_OTHER
    }

    private var lastOtherStartAtMs = 0L

    /** Media3 starts its own service several times per station; one of those says it all. */
    private fun recordStart(step: CrashStep) {
        if (step == CrashStep.RADIO_SERVICE_START_OTHER) {
            val now = SystemClock.elapsedRealtime()
            if (lastOtherStartAtMs != 0L && now - lastOtherStartAtMs < OTHER_START_STEP_INTERVAL_MS) return
            lastOtherStartAtMs = now
        }
        CrashRecorder.step(step)
    }

    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int {
        recordStart(startStep(intent))
        val isColdStart = awaitingFirstStartCommand
        awaitingFirstStartCommand = false
        if (intent != null && radioAlarmRequests.isAlarmRequest(intent)) {
            if (!de.darksoon.radiowave.core.player.PlaybackServiceIntents.isTrusted(this, intent)) {
                Log.w("RadioWaveAutoService", "Ignoring alarm action without a valid token")
                widgetPlaybackRequests.reject(startId)
                return START_NOT_STICKY
            }
            radioAlarmRequests.handle(intent, startId)
            return START_STICKY
        }
        if (intent != null && widgetPlaybackRequests.isWidgetRequest(intent)) {
            if (!de.darksoon.radiowave.core.player.PlaybackServiceIntents.isTrusted(this, intent)) {
                // Exported service: ignore widget actions that didn't come from our widget.
                Log.w("RadioWaveAutoService", "Ignoring widget action without a valid token")
                widgetPlaybackRequests.reject(startId)
                return START_NOT_STICKY
            }
            widgetPlaybackRequests.handle(intent, startId)
            // Same restart mode MediaSessionService uses for its own start commands.
            return START_STICKY
        }
        // Not only the very first start: after the process was killed, Android restarts this
        // sticky service on its own (null intent), so the key arrives as a later command.
        // An empty player means nothing to resume through Media3 either way.
        val playerEmpty = isSessionPlayerEmpty()
        val resumes = (isColdStart || playerEmpty) && intent != null && ForegroundObligation.isPlayKey(intent) &&
            handleMediaButtonStart(startId)
        // Every other command that may be a foreground start: Android wants startForeground()
        // even if nothing will play (audio focus refused, Wi-Fi only, nothing to do).
        if (!resumes && ForegroundObligation.mayBeOwed(intent) && !ForegroundObligation.isInForeground(this)) {
            widgetPlaybackRequests.enterForeground(justInCase = true)
        }
        return super.onStartCommand(intent, flags, startId)
    }

    /**
     * After a refused resumption Media3 still sets playWhenReady on the empty player, so the
     * car or the notification would show "Pause" although nothing plays. Undo that once
     * Media3 has applied it.
     */
    private fun clearDanglingPlayWhenReady() {
        serviceScope.launch {
            delay(DANGLING_PLAY_CLEAR_DELAY_MS)
            val player = mediaLibrarySession?.player ?: return@launch
            if (player.currentMediaItem == null && player.playWhenReady) player.playWhenReady = false
        }
    }

    /**
     * A play button reached [RadioWaveMediaButtonReceiver], which started this service with
     * startForegroundService(). Android then requires startForeground() within a few
     * seconds — but Media3 only goes foreground once the player is buffering/playing, and
     * playback resumption can legitimately end with nothing playing (no station, Wi-Fi-only
     * lock, audio focus refused). Same rule as for widget taps: go foreground right away and
     * leave the foreground again if nothing started within [MEDIA_BUTTON_START_WINDOW_MS].
     * False if something plays already: nothing done here.
     */
    private fun handleMediaButtonStart(startId: Int): Boolean {
        if (isAnythingStartingOrPlaying()) return false
        if (!widgetPlaybackRequests.enterForeground()) return true
        // Start the station ourselves. On a cold start the key reaches Media3 before its
        // notification controller is connected; Media3 then hands it to the platform session,
        // whose legacy PlaybackState does not advertise ACTION_PLAY, so the framework drops it
        // and onPlaybackResumption() is never called (verified on API 36).
        serviceScope.launch { resumeFromMediaButton() }
        mediaButtonStartWatchdog?.cancel()
        mediaButtonStartWatchdog = serviceScope.launch {
            val started = withTimeoutOrNull(MEDIA_BUTTON_START_WINDOW_MS) {
                combine(playerController.playerState, podcastPlayer.state) { radio, podcast ->
                    radio.isStartingOrPlaying() || podcast.isPlaying || podcast.isBuffering
                }.first { it }
            } != null
            if (started) return@launch
            val player = mediaLibrarySession?.player
            // After a refused resumption Media3 still calls play() on the empty player;
            // don't leave a dangling playWhenReady behind.
            if (player != null && player.currentMediaItem == null) player.playWhenReady = false
            val state = playerController.playerState.value
            val podcastState = podcastPlayer.state.value
            val somethingToShow = if (podcastPresented) {
                podcastState.episode != null && podcastState.error == null
            } else {
                state.currentStation != null && state.error == null
            }
            val stopMode = if (somethingToShow) {
                androidx.core.app.ServiceCompat.STOP_FOREGROUND_DETACH
            } else {
                androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE
            }
            androidx.core.app.ServiceCompat.stopForeground(this@RadioWaveAutoService, stopMode)
            stopSelf(startId)
            logInfo("Media button start: nothing playing after ${MEDIA_BUTTON_START_WINDOW_MS} ms, left foreground")
        }
        return true
    }

    /** Cold-start media key: same rules as [RadioWaveLibraryCallback.onPlaybackResumption]. */
    private suspend fun resumeFromMediaButton() {
        if (!settingsState.value.resumeOnMediaButton) return
        if (!carConnectPlayGuard.allowsResumption(settingsState.value.autoPlayOnAndroidAutoConnect)) {
            logInfo("Media button start: play right after the car connected, autoplay is off")
            return
        }
        if (isAnythingStartingOrPlaying()) return
        if (activePlaybackStartJob?.isActive == true) return
        if (isCallActive()) {
            logInfo("Media button start: call active, not resuming")
            return
        }
        // The podcast player was used last: continue its episode where it stopped.
        val target = resumeTarget()
        if (target is PodcastBrowse.ResumeTarget.EpisodeTarget) {
            if (isAnythingStartingOrPlaying()) return
            if (!episodeStartGate.tryEnter()) return // Media3's resumption started it already
            logInfo("Media button start: resuming episode ${target.episodeId}")
            playEpisodeInSession(target.episodeId)
            return
        }
        val station = resumptionStation() ?: run {
            logInfo("Media button start: no station to resume")
            return
        }
        // Media3 may have reached onPlaybackResumption() meanwhile and started it already.
        if (activePlaybackStartJob?.isActive == true) return
        logInfo("Media button start: resuming '${station.name}'")
        startStationPlayback(station)
    }

    private fun de.darksoon.radiowave.core.model.PlayerState.isStartingOrPlaying(): Boolean =
        isPlaying || isLoading || isBuffering

    private fun isAnythingStartingOrPlaying(): Boolean {
        if (playerController.playerState.value.isStartingOrPlaying()) return true
        val podcast = podcastPlayer.state.value
        return podcast.isPlaying || podcast.isBuffering
    }

    /** No item in the player the session shows (radio, or the hosted podcast player). */
    private fun isSessionPlayerEmpty(): Boolean {
        val player = if (podcastPresented) mediaLibrarySession?.player else playerController.sessionPlayer()
        return player?.currentMediaItem == null
    }

    /**
     * Shows the podcast player in this session (Android Auto, lock screen, notification 42,
     * headset keys) instead of the radio player.
     *
     * Why here and not in PodcastPlaybackService: Android Auto only connects to this
     * MediaLibraryService, and the media-button receiver only starts this service. One
     * session with a swapped player (Media3 MediaSession.setPlayer) keeps everything the car
     * and the system see in one place; the podcast service hands its session over meanwhile
     * ([PodcastPlayer.attachToExternalSession]), so there is never a second notification.
     * Any radio start swaps back ([presentRadio], via [PlaybackCoordinator]).
     */
    private fun presentPodcast() {
        if (podcastPresented || mediaLibrarySession == null) return
        // A radio start still retrying must not take over the episode, and neither may a
        // voice result that still waits for its play command.
        activePlaybackStartJob?.cancel()
        voiceStartGate.cancel()
        if (playerSwitch?.presentPodcast() == true) logInfo("Session shows the podcast player")
    }

    /**
     * Back to the radio player. The episode is paused first (it never keeps playing next to the
     * radio, and never moves back to the podcast service with a second notification), then the
     * idle podcast player is freed — see [SessionPlayerSwitch].
     */
    private fun presentRadio() {
        if (playerSwitch?.presentRadio() == true) logInfo("Session shows the radio player")
    }

    /**
     * While the session shows an episode: a finished episode hands the session back to the
     * radio (a later play key then follows the resume rules instead of replaying the episode),
     * and playback errors reach Android Auto as a session error with a readable message.
     */
    private fun observePodcastWhileShown() {
        serviceScope.launch {
            var lastError: de.darksoon.radiowave.core.podcast.playback.PodcastPlaybackError? = null
            var lastEnded = false
            podcastPlayer.state.collect { state ->
                val error = state.error
                // Only changes count: a stale "ended" or error of an earlier episode is no news.
                val justEnded = state.ended && !lastEnded
                val newError = error != null && error != lastError
                lastEnded = state.ended
                lastError = error
                if (!podcastPresented) return@collect
                if (justEnded) {
                    presentRadio()
                } else if (newError) {
                    sendPodcastError(error!!)
                }
            }
        }
    }

    /** Keeps "Next episode" and an open "Up next" list in the car current, only while an episode is loaded. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun observeEpisodeQueue() {
        serviceScope.launch {
            podcastPlayer.state.map { it.episode != null }.distinctUntilChanged()
                .flatMapLatest { loaded -> if (loaded) episodeQueue.episodeIds else flowOf(emptyList<Long>()) }
                .catch { error -> Log.w(LOG_TAG, "Up next is not available", error) }
                .collect { ids ->
                    val hadNext = episodeUpNext
                    episodeUpNext = ids.isNotEmpty()
                    if (podcastPresented && episodeUpNext != hadNext) refreshConnectedAutoControllers()
                    mediaLibrarySession?.notifyChildrenChanged(PodcastBrowse.QUEUE_ID, ids.size, null)
                }
        }
    }

    @UnstableApi
    private fun sendPodcastError(error: de.darksoon.radiowave.core.podcast.playback.PodcastPlaybackError) {
        val session = mediaLibrarySession ?: return
        val sessionError = when (error) {
            de.darksoon.radiowave.core.podcast.playback.PodcastPlaybackError.MOBILE_DATA_BLOCKED ->
                SessionError(SessionError.ERROR_INVALID_STATE, getString(R.string.auto_podcast_error_wifi_only))
            else -> SessionError(SessionError.ERROR_IO, getString(R.string.auto_podcast_error_source))
        }
        runCatching { session.sendError(sessionError) }
            .onFailure { Log.w(LOG_TAG, "Could not send podcast error", it) }
    }

    /** Plays [episodeId] in this session (media-button resume, Android Auto autoplay). */
    private fun playEpisodeInSession(episodeId: Long) {
        presentPodcast()
        podcastPlayer.play(episodeId)
    }

    private suspend fun resumeTarget(): PodcastBrowse.ResumeTarget {
        val lastSource = playbackCoordinator.lastSource()
        if (lastSource != PlaybackSource.PODCAST) return PodcastBrowse.ResumeTarget.Radio
        val episode = runCatching { podcastPlayer.lastEpisode() }.getOrNull()
        return PodcastBrowse.resumeTarget(lastSource, episode)
    }

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        // User swiped the app away from recents — they expect that to STOP playback
        // (reported: "app kept playing, had to hit pause in the notification").
        // Media3's default keeps the foreground service alive while playWhenReady is
        // true, which is right for music apps with queues but wrong for live radio.
        // stop() tears down playback, the wake lock, audio focus and the
        // foreground notification; stopSelf() then lets the (now background) service
        // shut down normally. NOT super.onTaskRemoved() first — the default would
        // see isPlaying and keep the service in the foreground.
        //
        // Exception: an ACTIVE Android Auto session. Swiping the phone task while
        // driving (e.g. clearing recents at a red light) must not silence the car —
        // AA playback is controlled from the head unit, not the phone UI task.
        if (automotiveSessionActive) return
        // Not a swipe: the invisible shortcut/tile trampoline finished, or the full-screen alarm
        // was left for another app; their own tasks (excluded from recents) went away.
        if (de.darksoon.radiowave.core.player.PlaybackServiceIntents.isSideTask(rootIntent)) return
        CrashRecorder.step(CrashStep.APP_SWIPED_AWAY)
        if (podcastPresented) {
            // An episode behaves like in its own service: save, keep playing if it plays.
            podcastPlayer.saveProgress()
            super.onTaskRemoved(rootIntent)
            return
        }
        playerController.stop()
        // stop() keeps the stream item in the (singleton) player. Drop it, so a later
        // media button reaches onPlaybackResumption() and starts through playStation()
        // instead of Media3 replaying the stale item without station state.
        playerController.sessionPlayer()?.clearMediaItems()
        stopSelf()
    }

    override fun onDestroy() {
        CrashRecorder.step(CrashStep.RADIO_SERVICE_DESTROYED)
        mediaButtonStartWatchdog?.cancel()
        neighborPreloadScheduler.stop()
        radioAlarmRequests.release()
        // Clear first so a late player-recreation can't touch the released session.
        playerController.setOnSessionPlayerChangedListener(null)
        playerController.setOnQueueItemSelectedListener(null)
        playbackCoordinator.removeStartListener(playbackStartListener)
        carConnectionTypeLiveData?.removeObserver(carConnectionObserver)
        carConnectionTypeLiveData = null
        mediaLibrarySession?.release()
        mediaLibrarySession = null
        // Pause before detaching: a playing episode must not move to its own service now.
        playerSwitch?.release()
        playerSwitch = null
        // Always disable automotive mode on teardown — if the user disconnected AA
        // without us seeing onDisconnected first, this is the backstop.
        playerController.setAutomotivePerformanceModeEnabled(false)
        serviceScope.cancel()
        super.onDestroy()
    }

    private inner class RadioWaveLibraryCallback : MediaLibrarySession.Callback {
        /**
         * Only known or system-trusted media controllers may connect (see [isTrustedController]); this keeps
         * rogue apps from binding to the exported service and injecting playback commands.
         * Accepted controllers get the full library, session and player commands — see
         * [AutoConnection] for why this must not start from Media3's default result.
         */
        override fun onConnectAsync(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<ConnectionResult> {
            val pkg = controller.packageName
            // isTrusted: system, MEDIA_CONTENT_CONTROL holders (e.g. a car's media app or an
            // assistant not in the list) and apps the user gave notification access.
            if (pkg != packageName && !isTrustedController(pkg) && !controller.isTrusted) {
                Log.w(LOG_TAG, "Rejected media controller $pkg")
                return Futures.immediateFuture(ConnectionResult.reject())
            }
            return Futures.immediateFuture(
                AutoConnection.accepted(
                    listOf(
                        MediaButtons.COMMAND_PREVIOUS,
                        MediaButtons.COMMAND_NEXT,
                        CUSTOM_COMMAND_SKIP_BACK,
                        CUSTOM_COMMAND_SKIP_FORWARD,
                        CUSTOM_COMMAND_NEXT_EPISODE,
                        SongBookmarkButton.COMMAND,
                    ),
                ),
            )
        }

        override fun onPostConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ) {
            super.onPostConnect(session, controller)
            session.setSessionExtras(controller, buildAutoSessionExtras())
            session.setMediaButtonPreferences(controller, mediaButtonsFor(controller, settingsState.value))
            // Promote to automotive performance mode if the connecting controller is
            // an Android Auto / Automotive package. Phone-only controllers leave the
            // buffer profile on the user's regular setting.
            //
            // Order matters: enable automotive mode FIRST so the auto-resume below
            // builds the player with the low-load SMALL buffer (fast start) instead
            // of the LARGE timeshift-guard buffer. Auto-resume also moved here from
            // onGetSession because onPostConnect fires once the connection is fully
            // established — the car audio route is far more likely to be ready, so
            // the audio-focus request actually succeeds.
            if (isAutomotiveController(controller)) {
                val carJustConnected = !automotiveSessionActive
                if (carJustConnected) carConnectPlayGuard.onCarConnected()
                automotiveSessionActive = true
                if (carJustConnected) refreshButtonsForCar()
                playerController.setAutomotivePerformanceModeEnabled(true)
                // An episode already playing on the phone: the car shows and controls it.
                val podcast = podcastPlayer.state.value
                if (podcast.isPlaying || podcast.isBuffering) presentPodcast()
                tryAutoResumeOnConnect()
            }
        }

        override fun onDisconnected(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ) {
            super.onDisconnected(session, controller)
            // Only act when the LAST automotive controller leaves AND we actually
            // had an automotive session — a plain phone-side controller disconnect
            // during normal phone playback must not pause anything.
            val anyAutoLeft = session.connectedControllers.any { isAutomotiveController(it) }
            if (!anyAutoLeft && automotiveSessionActive) {
                automotiveSessionActive = false
                carConnectPlayGuard.onCarDisconnected()
                refreshButtonsForCar()
                // User left the car: pause so playback doesn't suddenly continue on
                // the phone speaker. Pause FIRST so the automotive-mode-disable below
                // sees !isPlaying and skips its buffer-profile rebuild/restart.
                playerController.pauseForExternalPlayback()
                podcastPlayer.pause()
                playerController.setAutomotivePerformanceModeEnabled(false)
                // Record when this pause happened — see tryAutoResumeOnConnect's
                // DISCONNECT_RESUME_GUARD_MS check. Previously this cleared
                // lastAutoResumeAttemptAtMs to 0 so "a brief AA drop + quick
                // reconnect" could resume instantly — but AUTO_RESUME_CONNECT_COOLDOWN_MS
                // is only ever compared against the timestamp of the LAST successful
                // onPostConnect, which after any real, sustained drive is already many
                // seconds/minutes old — so that cooldown was already naturally expired
                // by the time of a genuine disconnect regardless of this reset, meaning
                // the reset provided no real protection in the common case: a SPURIOUS
                // reconnect blip during the car's actual teardown/ignition-off sequence
                // (head units commonly bounce the connection once before fully dropping
                // it) could freely call tryAutoResumeOnConnect() again and resume
                // playback on the phone speaker moments after the user genuinely left —
                // this was the "keeps playing after getting out of the car" bug reported
                // multiple times despite the pause above working correctly. A direct,
                // dedicated guard below closes this regardless of the other cooldown's
                // staleness.
                lastDisconnectPauseAtMs = SystemClock.elapsedRealtime()
            }
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val root = browsableItem(ROOT_ID, getString(R.string.auto_root_title))
            return Futures.immediateFuture(LibraryResult.ofItem(root, params))
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            return libraryFuture("getItem($mediaId)", fallback = { LibraryResult.ofError(SessionError.ERROR_UNKNOWN) }) {
                val item = resolveBrowsableItem(mediaId)
                    ?: resolvePodcastItem(mediaId)
                    ?: resolveFavoriteFolderItem(mediaId)
                    ?: resolvePlayableItem(mediaId)
                    ?: return@libraryFuture LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
                LibraryResult.ofItem(item, null)
            }
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            return libraryFuture("getChildren($parentId)", fallback = { loadErrorResult(parentId, page, pageSize, params) }) {
                val children = when (parentId) {
                    ROOT_ID -> buildRootChildren()

                    FAVORITES_ID -> buildFavoritesChildren()
                    RECENTS_ID -> buildQuickAccessChildren()
                    TOP_STATIONS_ID -> buildDiscoverChildren()
                    GENRES_ID -> asGenreChildren(loadGenresResult())
                    PodcastBrowse.PODCASTS_ID -> buildPodcastsChildren()
                    PodcastBrowse.CONTINUE_ID -> buildContinueEpisodesChildren()
                    PodcastBrowse.QUEUE_ID -> buildUpNextChildren()
                    else -> PodcastBrowse.parsePodcastId(parentId)?.let { podcastId ->
                        buildPodcastEpisodesChildren(podcastId)
                    } ?: FavoriteFolderBrowse.parseFolderId(parentId)?.let { folderId ->
                        buildFavoriteFolderChildren(folderId)
                    } ?: run {
                        val genreTag = parentId
                            .removePrefix(GENRE_PREFIX)
                            .trim()
                            .takeUnless { it.isBlank() }
                        if (genreTag != null) {
                            asStationChildren(loadStationsByGenreResult(genreTag))
                        } else {
                            emptyList()
                        }
                    }
                }
                val paged = paginate(children, page, pageSize)
                LibraryResult.ofItemList(ImmutableList.copyOf(paged), params)
            }
        }

        /**
         * Media3 playback resumption: a play request (headset / Bluetooth media button via
         * the manifest's MediaButtonReceiver, or the System UI media card) arrived while the
         * player has nothing loaded — typically after a reboot or after the process was
         * killed.
         *
         * `isForPlayback == false`: System UI only wants metadata for its resumption card.
         *
         * `isForPlayback == true`: we deliberately do NOT hand the items back to Media3.
         * Media3 would put them straight onto the ExoPlayer and prepare it, bypassing
         * [PlayerController.playStation] — and with it the Wi-Fi-only policy, stream-quality
         * selection, recents and the reconnect state. Instead the station is started through
         * the same path every other Auto/notification start uses, and the future fails with
         * [PlaybackStartedByServiceException]. Media3 then runs its play-button action on the
         * player (prepare() if idle, play()), which by then already holds our stream — we wait
         * for the first start attempt. Media3 logs that failure once per resumption; that log
         * line is expected.
         *
         * Settings/call guards exist twice on purpose: [RadioWaveMediaButtonReceiver] refuses
         * before a foreground service is started; this callback covers System UI's card and
         * play requests while the service is already running. A cold start that ends with
         * nothing playing is cleaned up by [handleMediaButtonStart].
         */
        @UnstableApi
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            if (!settingsState.value.resumeOnMediaButton) {
                logInfo("Playback resumption disabled in settings")
                clearDanglingPlayWhenReady()
                return Futures.immediateFailedFuture(
                    PlaybackStartedByServiceException("Playback resumption disabled in settings"),
                )
            }
            // The car's automatic play right after connecting (not the driver): only with
            // "Autoplay on Android Auto connect". Metadata requests (System UI card) are fine.
            if (isForPlayback &&
                !carConnectPlayGuard.allowsResumption(settingsState.value.autoPlayOnAndroidAutoConnect)
            ) {
                logInfo("Playback resumption right after the car connected, autoplay is off (controller=${controller.packageName})")
                clearDanglingPlayWhenReady()
                return Futures.immediateFailedFuture(
                    PlaybackStartedByServiceException("Car connected just now, autoplay is off"),
                )
            }
            return serviceFuture {
                // The podcast player was used last: its episode, as real items. Media3 puts
                // them on the session's player, which by then is the podcast player.
                val target = resumeTarget()
                if (target is PodcastBrowse.ResumeTarget.EpisodeTarget) {
                    return@serviceFuture episodeResumption(target.episodeId, isForPlayback, controller)
                }
                val station = resumptionStation()
                    ?: throw PlaybackStartedByServiceException("No station to resume")
                if (!isForPlayback) {
                    @UnstableApi
                    MediaSession.MediaItemsWithStartPosition(
                        listOf(resumptionPreviewItem(station)),
                        0,
                        C.TIME_UNSET,
                    )
                } else {
                    if (isCallActive()) {
                        throw PlaybackStartedByServiceException("Call active, not resuming")
                    }
                    // Media3 presses play on the session's player afterwards: the radio's.
                    presentRadio()
                    if (activePlaybackStartJob?.isActive == true) {
                        // Android Auto's autoplay-on-connect (or another start) is already
                        // bringing up a station — don't restart the stream on top of it.
                        logInfo("Playback resumption: a start is already in progress")
                    } else {
                        logInfo("Playback resumption for '${station.name}' (controller=${controller.packageName})")
                        val firstAttempt = CompletableDeferred<Boolean>()
                        startStationPlayback(station, firstAttempt)
                        withTimeoutOrNull(RESUMPTION_START_WAIT_MS) { firstAttempt.await() }
                    }
                    throw PlaybackStartedByServiceException("Started '${station.name}' via service path")
                }
            }
        }

        /**
         * Play key while the player is empty, e.g. after Android restarted the killed process
         * on its own: the key then reaches the (restored) platform session instead of
         * [RadioWaveMediaButtonReceiver]. Media3 forwards it to the legacy session, whose
         * PlaybackState lacks ACTION_PLAY, so the framework would drop it silently.
         */
        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: android.content.Intent,
        ): Boolean {
            if (!podcastPresented) {
                // Next/previous from headphones or a Bluetooth car: with one station loaded the
                // player has no next entry, and Media3 would drop the key.
                adjacentKeyStep(intent)?.let { (step, isPress) ->
                    if (isPress) serviceScope.launch { playAdjacentStation(step) }
                    return true
                }
            }
            if (!ForegroundObligation.isPlayKey(intent)) return super.onMediaButtonEvent(session, controllerInfo, intent)
            val keyEvent = androidx.core.content.IntentCompat.getParcelableExtra(
                intent,
                android.content.Intent.EXTRA_KEY_EVENT,
                android.view.KeyEvent::class.java,
            )
            val playerEmpty = isSessionPlayerEmpty()
            if (keyEvent == null || !playerEmpty) return super.onMediaButtonEvent(session, controllerInfo, intent)
            if (keyEvent.action == android.view.KeyEvent.ACTION_DOWN && keyEvent.repeatCount == 0) {
                serviceScope.launch { resumeFromMediaButton() }
            }
            return true
        }

        @UnstableApi
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            if (isAutomotiveController(controller)) CrashRecorder.step(CrashStep.AUTO_ITEM_TAPPED)
            return serviceFuture {
                val resolvedStartIndex = when {
                    startIndex >= 0 && startIndex < mediaItems.size -> startIndex
                    mediaItems.isNotEmpty() -> 0
                    else -> -1
                }
                val selected = mediaItems.getOrNull(resolvedStartIndex)
                // An episode from the "Podcasts" branch: the podcast player plays it.
                PodcastBrowse.parseEpisodeId(selected?.mediaId)?.let { episodeId ->
                    return@serviceFuture prepareEpisodeInSession(episodeId)
                }
                // "Hey Google, spiele SWR3 auf RadioWave" / voice search in Android Auto:
                // Media3 turns the session's play-from-search into an item that only carries
                // requestMetadata.searchQuery (+ the assistant's extras).
                val voiceRequest = selected?.let(VoiceSearchItems::requestOrNull)
                if (voiceRequest != null) {
                    return@serviceFuture prepareVoiceRequest(mediaSession, controller, voiceRequest)
                }
                voiceStartGate.cancel()
                val station = selected?.let { resolveOrCreateStation(it) }
                if (station != null) {
                    // Media3 puts the returned item on the session's player: that must be the
                    // radio player again before this future completes.
                    presentRadio()
                    startStationPlayback(station)
                    val resolvedItem = stationItem(station)
                    @UnstableApi
                    MediaSession.MediaItemsWithStartPosition(
                        mutableListOf(resolvedItem),
                        0,
                        0L,
                    )
                } else {
                    CrashRecorder.step(CrashStep.AUTO_ITEM_UNKNOWN)
                    logInfo("Auto onSetMediaItems unresolved; size=${mediaItems.size}, startIndex=$startIndex")
                    @UnstableApi
                    MediaSession.MediaItemsWithStartPosition(
                        mediaItems,
                        resolvedStartIndex,
                        startPositionMs,
                    )
                }
            }
        }

        /**
         * Starts a voice result once Media3 has applied the controller's commands: right away
         * for "play from search", only on a later play for "prepare from search" (see
         * [VoiceStartGate]). A merely prepared result is not buffered in the background.
         */
        @UnstableApi
        override fun onPlayerInteractionFinished(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            playerCommands: Player.Commands,
        ) {
            if (!voiceStartGate.hasPending()) return
            // The gate only ever holds a radio result: with an episode in the session the
            // commands were meant for the podcast player, which must never be stopped here.
            if (podcastPresented) {
                voiceStartGate.cancel()
                return
            }
            val player = session.player
            val station = voiceStartGate.onInteractionFinished(
                playWhenReady = player.playWhenReady,
                currentMediaItemId = player.currentMediaItem?.mediaId,
                nowMs = SystemClock.elapsedRealtime(),
            )
            when {
                station != null -> {
                    logInfo("Voice search: starting '${station.name}'")
                    startStationPlayback(station)
                }
                voiceStartGate.hasPending() && player.playbackState != Player.STATE_IDLE -> {
                    // Prepared only: keep the item (shown as the next station), no download yet.
                    logInfo("Voice search: prepared, waiting for play")
                    player.stop()
                }
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<List<MediaItem>> {
            return serviceFuture {
                val mapped = mediaItems.mapNotNull { item ->
                    // Episodes are only played on their own (onSetMediaItems), never queued as radio.
                    if (PodcastBrowse.parseEpisodeId(item.mediaId) != null) return@mapNotNull null
                    resolvePlayableItem(
                        mediaId = item.mediaId,
                        mediaUri = item.localConfiguration?.uri?.toString(),
                    ) ?: resolveOrCreateStation(item)?.let(::stationItem)
                }
                logInfo("Auto onAddMediaItems mapped=${mapped.size}/${mediaItems.size}")
                mapped
            }
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onPlayerCommandRequest(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            playerCommand: Int,
        ): Int {
            if (podcastPresented) {
                // Next/previous on an episode (steering wheel, headset double-press): skip
                // 30 s forward / 15 s back instead of jumping to the end or the start.
                return when (playerCommand) {
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT -> {
                        podcastPlayer.skipForward()
                        SessionResult.RESULT_INFO_SKIPPED
                    }

                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS -> {
                        podcastPlayer.skipBack()
                        SessionResult.RESULT_INFO_SKIPPED
                    }

                    else -> SessionResult.RESULT_SUCCESS
                }
            }
            // Handled here in full: with RESULT_SUCCESS Media3 would also move the player itself
            // to the next entry. Steering wheel and headset keys arrive as SEEK_TO_NEXT/PREVIOUS.
            return when (playerCommand) {
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT -> {
                    skipToAdjacentStation(+1)
                    SessionResult.RESULT_INFO_SKIPPED
                }

                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS -> {
                    skipToAdjacentStation(-1)
                    SessionResult.RESULT_INFO_SKIPPED
                }

                else -> SessionResult.RESULT_SUCCESS
            }
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            return serviceFuture {
                val resultCode = when (customCommand.customAction) {
                    // Episode shown: the back/forward buttons (also a stale radio layout) skip.
                    CUSTOM_ACTION_SKIP_BACK -> skipPodcast(forward = false)
                    CUSTOM_ACTION_SKIP_FORWARD -> skipPodcast(forward = true)
                    CUSTOM_ACTION_NEXT_EPISODE -> playNextEpisode()
                    CUSTOM_ACTION_PREVIOUS.takeIf { podcastPresented } -> skipPodcast(forward = false)
                    CUSTOM_ACTION_NEXT.takeIf { podcastPresented } -> skipPodcast(forward = true)

                    CUSTOM_ACTION_PREVIOUS -> {
                        if (playAdjacentStation(-1)) SessionResult.RESULT_SUCCESS
                        else SessionResult.RESULT_ERROR_NOT_SUPPORTED
                    }

                    CUSTOM_ACTION_NEXT -> {
                        if (playAdjacentStation(+1)) SessionResult.RESULT_SUCCESS
                        else SessionResult.RESULT_ERROR_NOT_SUPPORTED
                    }

                    SongBookmarkButton.ACTION -> onSongBookmarkTapped(args, customCommand.customExtras)

                    else -> SessionResult.RESULT_ERROR_NOT_SUPPORTED
                }
                SessionResult(resultCode)
            }
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            val normalized = sanitizeSearchQuery(query)
            if (normalized.isBlank()) return Futures.immediateFuture(LibraryResult.ofVoid(params))
            return libraryFuture("search", fallback = { LibraryResult.ofVoid(params) }) {
                val results = searchStations(normalized)
                searchCache[normalized.lowercase(Locale.ROOT)] = results
                session.notifySearchResultChanged(browser, normalized, results.size, params)
                logInfo("Auto search '$normalized' -> ${results.size} results")
                LibraryResult.ofVoid(params)
            }
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            return libraryFuture("getSearchResult", fallback = { loadErrorResult(query, page, pageSize, params) }) {
                val normalized = sanitizeSearchQuery(query).lowercase(Locale.ROOT)
                val cached = searchCache[normalized].orEmpty()
                val candidates = if (cached.isNotEmpty()) {
                    cached
                } else {
                    searchStations(normalized).also { fresh ->
                        searchCache[normalized] = fresh
                    }
                }
                val resolvedItems = if (candidates.isEmpty()) {
                    listOf(
                        infoItem(
                            id = "info:no-search-results:${SystemClock.elapsedRealtime()}",
                            title = getString(R.string.auto_no_results_for, query),
                        ),
                    )
                } else {
                    candidates.map(::stationItem)
                }
                val items = paginate(resolvedItems, page, pageSize)
                LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
            }
        }
    }

    /**
     * Resolves a spoken request (see [VoiceSearchResolver]) and hands the station back as the
     * media item. Whether it plays is decided by the commands that come with the request
     * ([VoiceStartGate], [RadioWaveLibraryCallback.onPlayerInteractionFinished]): play from
     * search starts it, prepare from search does not. Nothing found: the controller gets a
     * readable error (Android Auto shows it) and the future fails, so Media3 leaves the
     * player untouched.
     */
    @UnstableApi
    private suspend fun prepareVoiceRequest(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        request: VoiceSearchRequest,
    ): MediaSession.MediaItemsWithStartPosition {
        val match = voiceSearchResolver.resolve(request)
        // "Play RadioWave" without a station name on a fresh install (nothing played yet):
        // start the most popular station instead of refusing — the Assistant expects playback.
        val fallbackStation = if (match == null && request.searchText.isBlank() && request.genreText.isBlank()) {
            loadTopStationsResult().getOrNull()?.firstOrNull { it.streamUrl.isNotBlank() }
        } else {
            null
        }
        if (match == null && fallbackStation != null) {
            logInfo("Voice search without a station and nothing to resume: top station '${fallbackStation.name}'")
            val item = stationItem(fallbackStation)
            presentRadio()
            voiceStartGate.offer(fallbackStation, item.mediaId, SystemClock.elapsedRealtime())
            return MediaSession.MediaItemsWithStartPosition(mutableListOf(item), 0, 0L)
        }
        if (match == null) {
            voiceStartGate.cancel()
            val spoken = request.searchText.ifBlank { request.genreText }
            logInfo("Voice search '${spoken}' (focus=${request.focus}) found nothing")
            val message = if (spoken.isBlank()) {
                getString(R.string.auto_voice_nothing_to_resume)
            } else {
                getString(R.string.auto_voice_no_station_for, spoken)
            }
            session.sendError(controller, SessionError(SessionError.ERROR_BAD_VALUE, message))
            throw VoiceSearchNotFoundException(message)
        }
        logInfo("Voice search '${request.searchText}' -> '${match.station.name}' (${match.source}, ${"%.2f".format(Locale.ROOT, match.score)})")
        val item = stationItem(match.station)
        // Media3 puts the returned item on the session's player: with an episode shown that
        // would be the podcast ExoPlayer. Pause the episode and put the radio player back first.
        presentRadio()
        voiceStartGate.offer(match.station, item.mediaId, SystemClock.elapsedRealtime())
        return MediaSession.MediaItemsWithStartPosition(mutableListOf(item), 0, 0L)
    }

    /**
     * @param firstAttemptDone completed with the result of the first start attempt (or with
     *   `false` if the job is cancelled/fails before that), so a caller can wait until
     *   [PlayerController.playStation] has put the stream on the player — see
     *   [RadioWaveLibraryCallback.onPlaybackResumption].
     */
    private fun startStationPlayback(
        station: Station,
        firstAttemptDone: CompletableDeferred<Boolean>? = null,
    ) {
        CrashRecorder.step(CrashStep.AUTO_START)
        logInfo("Auto start playback '${station.name}' (${station.streamUrl})")
        // Cancel any previous start attempt so the newest user/system intent always wins.
        // This prevents an old retry-loop from overwriting a station the user just selected.
        activePlaybackStartJob?.cancel()
        activePlaybackStartJob = serviceScope.launch {
            try {
                // Resolve quality once, outside the retry loop, to avoid repeated I/O calls
                // and to ensure all retry attempts use the same resolved stream URL.
                val selectedStation = runCatching {
                    streamQualityResolver.resolve(station = station, automotiveMode = automotiveSessionActive)
                }.getOrDefault(station)

                repeat(AUTO_RESUME_MAX_ATTEMPTS) { attemptIndex ->
                    ensureActive() // bail immediately if a newer call cancelled us
                    val started = performPlaybackStart(selectedStation)
                    firstAttemptDone?.complete(started) // no-op after the first attempt
                    delay(AUTO_RESUME_VERIFY_DELAY_MS)
                    ensureActive() // bail after delay too — user may have switched stations
                    val shouldRetry = !started || shouldRetryPlayback(selectedStation)
                    if (!shouldRetry) return@launch
                    if (attemptIndex < AUTO_RESUME_MAX_ATTEMPTS - 1) {
                        CrashRecorder.step(CrashStep.AUTO_START_AGAIN)
                        logInfo(
                            "Auto playback verify failed, retrying '${selectedStation.name}' " +
                                "(${attemptIndex + 2}/$AUTO_RESUME_MAX_ATTEMPTS)",
                        )
                    }
                }
            } finally {
                firstAttemptDone?.complete(false) // cancelled or failed before the first attempt
            }
        }
    }

    private fun skipPodcast(forward: Boolean): Int {
        if (!podcastPresented) return SessionResult.RESULT_ERROR_NOT_SUPPORTED
        if (forward) podcastPlayer.skipForward() else podcastPlayer.skipBack()
        return SessionResult.RESULT_SUCCESS
    }

    /** Previous/next keys keep skipping within the episode; this button leaves it for the next one. */
    private fun playNextEpisode(): Int {
        if (!podcastPresented || !episodeUpNext) return SessionResult.RESULT_ERROR_NOT_SUPPORTED
        podcastPlayer.playNextInQueue()
        return SessionResult.RESULT_SUCCESS
    }

    /**
     * An episode picked in Android Auto: shows the podcast player in the session and returns
     * the episode's item (downloaded file or stream) with its saved position. Media3 then sets
     * it on the session's player — the podcast player — and starts it. The Wi-Fi-only rule is
     * enforced by [PodcastPlayer] when playback starts.
     */
    @UnstableApi
    private suspend fun prepareEpisodeInSession(episodeId: Long): MediaSession.MediaItemsWithStartPosition {
        // Tapping the episode that is already loaded continues it where it is, instead of going
        // back to the last saved position.
        val prepared = podcastPlayer.loadedEpisode(episodeId)
            ?: podcastPlayer.loadEpisode(episodeId)
            ?: throw IllegalArgumentException("Unknown episode $episodeId")
        presentPodcast()
        logInfo("Auto plays episode $episodeId")
        return MediaSession.MediaItemsWithStartPosition(listOf(prepared.item), 0, prepared.startPositionMs)
    }

    /** [RadioWaveLibraryCallback.onPlaybackResumption] when the podcast player was used last. */
    @UnstableApi
    private suspend fun episodeResumption(
        episodeId: Long,
        isForPlayback: Boolean,
        controller: MediaSession.ControllerInfo,
    ): MediaSession.MediaItemsWithStartPosition {
        if (!isForPlayback) {
            // Metadata only (System UI card): no artwork, the network may not be up yet.
            val episode = podcastRepository.getEpisode(episodeId)
                ?: throw PlaybackStartedByServiceException("Episode $episodeId is gone")
            val podcast = podcastRepository.getPodcast(episode.podcastId)
            return MediaSession.MediaItemsWithStartPosition(
                listOf(episodeItem(episode, podcast?.title, withArtwork = false)),
                0,
                C.TIME_UNSET,
            )
        }
        if (isCallActive()) throw PlaybackStartedByServiceException("Call active, not resuming")
        if (isAnythingStartingOrPlaying()) throw PlaybackStartedByServiceException("Already playing")
        // The service's own media-key handling started it already: Media3 just presses play.
        if (!episodeStartGate.tryEnter()) throw PlaybackStartedByServiceException("Episode start in progress")
        logInfo("Playback resumption for episode $episodeId (controller=${controller.packageName})")
        return prepareEpisodeInSession(episodeId)
    }

    /**
     * For browse and search calls: the future always completes with a result, never with an
     * exception and never later than [LIBRARY_CALL_TIMEOUT_MS]. Android Auto shows "content could
     * not be loaded" for a failed call; with [fallback] it shows a readable entry instead.
     */
    private fun <T : Any> libraryFuture(
        label: String,
        fallback: () -> T,
        block: suspend () -> T,
    ): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        val job = serviceScope.launch {
            val result = try {
                withTimeoutOrNull(LIBRARY_CALL_TIMEOUT_MS) { block() }
                    ?: fallback().also { Log.w(LOG_TAG, "$label: no result within $LIBRARY_CALL_TIMEOUT_MS ms") }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(LOG_TAG, "$label failed", error)
                fallback()
            }
            future.set(result)
        }
        // Service destroyed (scope cancelled) before an answer: still answer.
        job.invokeOnCompletion {
            if (!future.isDone) runCatching(fallback).onSuccess { future.set(it) }
        }
        return future
    }

    /** One non-playable entry "Couldn't load — check connection" instead of a failed call. */
    private fun loadErrorResult(
        key: String,
        page: Int,
        pageSize: Int,
        params: MediaLibraryService.LibraryParams?,
    ): LibraryResult<ImmutableList<MediaItem>> {
        val items = listOf(infoItem("info:load-error:${key.hashCode()}:${SystemClock.elapsedRealtime()}", getString(R.string.auto_network_error)))
        return LibraryResult.ofItemList(ImmutableList.copyOf(paginate(items, page, pageSize)), params)
    }

    private fun <T> serviceFuture(block: suspend () -> T): ListenableFuture<T> {
        val future = SettableFuture.create<T>()
        serviceScope.launch {
            runCatching { block() }
                .onSuccess(future::set)
                .onFailure(future::setException)
        }
        return future
    }

    private fun shouldRetryPlayback(station: Station): Boolean {
        val state = playerController.playerState.value
        val activePlayer = playerController.ensureSessionPlayer()

        // If the station changed, someone else took over — don't retry.
        val sameStation = state.currentStation?.streamUrl == station.streamUrl
        if (!sameStation) return false

        // A hard error means we should retry with a fresh connection.
        if (state.error != null) return true

        val playbackState = activePlayer.playbackState

        // STATE_IDLE or STATE_ENDED after a play attempt means the stream died — retry.
        if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) return true

        // STATE_BUFFERING or STATE_READY means the player is working normally —
        // do NOT restart. Buffering on car/cellular can legitimately take several seconds.
        // Restarting here kills the buffer that was filling and causes the "hangs forever" loop.
        if (playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY) return false

        // Fallback: if nothing is playing and no clear progress indicator, retry.
        return !state.isPlaying && !state.isLoading && !state.isBuffering
    }

    /**
     * Performs a single playback-start attempt for [station] (already quality-resolved).
     *
     * Order is important to avoid a double-prepare race:
     * 1. Build the queue media-items list FIRST (I/O, no player interaction).
     * 2. Call [playerController.playStation] which issues the only player.stop/setMediaItem/prepare.
     * 3. Update queue metadata on the player AFTER prepare — using [applyAutoQueueMetadata]
     *    which sets the full item list WITHOUT calling prepare() again.
     */
    private suspend fun performPlaybackStart(station: Station): Boolean {
        // Pre-build the queue before touching the player to minimise the gap between
        // playStation() and the metadata update — and to avoid any I/O mid-prepare.
        val queue = buildAutoQueue(station)

        playerController.playStation(station)

        val stateAfterStart = playerController.playerState.value
        val sameStation = stateAfterStart.currentStation?.streamUrl == station.streamUrl
        val blockedBeforePlayerStart =
            sameStation &&
                stateAfterStart.error != null &&
                !stateAfterStart.isLoading &&
                !stateAfterStart.isBuffering &&
                !stateAfterStart.isPlaying
        if (blockedBeforePlayerStart) {
            CrashRecorder.step(CrashStep.AUTO_START_BLOCKED)
            logInfo("Auto playback start blocked for '${station.name}', will retry")
            return false
        }

        recentRepository.addRecentStation(station)
        val activePlayer = playerController.ensureSessionPlayer()
        // Apply queue metadata without re-preparing the player (fix for double-prepare bug).
        applyAutoQueueMetadata(activePlayer, station, queue)
        if (podcastPresented) presentRadio() else mediaLibrarySession?.setPlayer(playerController.ensureSessionView())
        refreshConnectedAutoControllers()
        activePlayer.playWhenReady = true
        activePlayer.play()
        return true
    }

    /**
     * Updates the player's media-item list for Android Auto queue navigation WITHOUT
     * calling [Player.prepare]. The player was already prepared by [playerController.playStation];
     * calling prepare() again would kill the buffer that is currently filling.
     *
     * For single-item queues we skip the setMediaItems call entirely — the single item
     * was already set by playStation.
     */
    private fun applyAutoQueueMetadata(player: Player, selectedStation: Station, queue: List<Station>) {
        currentAutoQueue = queue
        if (queue.size <= 1) return

        val startIndex = queue.indexOfFirst { candidate ->
            candidate.uuid == selectedStation.uuid || candidate.streamUrl == selectedStation.streamUrl
        }
        if (startIndex == -1) return

        val mediaItems = queue.map(::stationItem)
        AutoQueuePlaylist.show(player, mediaItems, startIndex)
    }

    private suspend fun buildAutoQueue(selectedStation: Station): List<Station> {
        val favorites = loadFavorites()
        val quickAccess = loadQuickAccess()
        val source = when {
            favorites.any { it.uuid == selectedStation.uuid || it.streamUrl == selectedStation.streamUrl } ->
                // With folders, prev/next stays inside the folder (or the unfiled favorites)
                // the station is listed in, matching what the driver sees in the browse tree.
                loadGroupedFavorites()
                    ?.let { grouped -> FavoriteFolderBrowse.queueFor(grouped, selectedStation) }
                    ?.take(MAX_CHILDREN)
                    ?: favorites
            quickAccess.any { it.uuid == selectedStation.uuid || it.streamUrl == selectedStation.streamUrl } -> quickAccess
            else -> listOf(selectedStation)
        }
        return source
            .map { station ->
                if (station.uuid == selectedStation.uuid || station.streamUrl == selectedStation.streamUrl) {
                    selectedStation
                } else {
                    station
                }
            }
            .distinctBy { it.uuid }
    }

    // Result, not a plain list-with-default: onGetChildren needs to tell a genuinely
    // empty catalog apart from a transient failure (bad cellular in a moving car is
    // the common case) so the car UI can show "check connection" instead of the
    // misleading "no stations available" for both cases alike.
    private suspend fun loadTopStationsResult(): Result<List<Station>> = withContext(Dispatchers.IO) {
        runCatching { withBrowseTimeout { stationRepository.getTopStations().first().take(MAX_CHILDREN) } }
    }

    /**
     * Directory lists in the car: the repository answers from its local copy right away, but on
     * a first start without one it waits for the network (several mirrors, each with its own
     * timeouts). Android Auto expects content within 10 seconds, so give up earlier and show
     * the "check connection" entry instead.
     */
    private suspend fun <T> withBrowseTimeout(block: suspend () -> T): T =
        kotlinx.coroutines.withTimeout(BROWSE_REMOTE_TIMEOUT_MS) { block() }

    private suspend fun loadTopStations(): List<Station> = loadTopStationsResult().getOrDefault(emptyList())

    private suspend fun loadGenresResult(): Result<List<Genre>> = withContext(Dispatchers.IO) {
        runCatching { withBrowseTimeout { stationRepository.getTags().first().take(MAX_GENRES) } }
    }

    private suspend fun loadGenres(): List<Genre> = loadGenresResult().getOrDefault(emptyList())

    private suspend fun loadStationsByGenreResult(tag: String): Result<List<Station>> = withContext(Dispatchers.IO) {
        runCatching { withBrowseTimeout { stationRepository.getStationsByTag(tag).first().take(MAX_CHILDREN) } }
    }

    private suspend fun loadFavoritesResult(): Result<List<Station>> = withContext(Dispatchers.IO) {
        runCatching { favoriteRepository.getFavorites().first().take(MAX_CHILDREN) }
    }

    private suspend fun loadFavorites(): List<Station> = loadFavoritesResult().getOrDefault(emptyList())

    private suspend fun loadGroupedFavoritesResult(): Result<GroupedFavorites> = withContext(Dispatchers.IO) {
        runCatching { favoriteRepository.getGroupedFavorites().first() }
    }

    private suspend fun loadGroupedFavorites(): GroupedFavorites? = loadGroupedFavoritesResult().getOrNull()

    /**
     * "Favorites" node: a flat list as before, or — once a folder holds stations — the
     * non-empty folders first, then the favorites without a folder (see [FavoriteFolderBrowse]).
     */
    private suspend fun buildFavoritesChildren(): List<MediaItem> {
        val grouped = loadGroupedFavoritesResult().getOrElse {
            // Folder data unavailable: fall back to the plain list rather than an error.
            return asStationChildren(loadFavorites())
        }
        val entries = FavoriteFolderBrowse.favoritesEntries(grouped, MAX_CHILDREN)
        if (entries.isEmpty()) return asStationChildren(emptyList())
        return entries.map { entry ->
            when (entry) {
                is FavoriteFolderBrowse.Entry.Folder -> favoriteFolderItem(entry.folder, entry.stationCount)
                is FavoriteFolderBrowse.Entry.StationEntry -> stationItem(entry.station)
            }
        }
    }

    private suspend fun buildFavoriteFolderChildren(folderId: Long): List<MediaItem> {
        val stations = loadGroupedFavorites()
            ?.let { grouped -> FavoriteFolderBrowse.folderStations(grouped, folderId, MAX_CHILDREN) }
            .orEmpty()
        return asStationChildren(stations)
    }

    private suspend fun resolveFavoriteFolderItem(mediaId: String): MediaItem? {
        val folderId = FavoriteFolderBrowse.parseFolderId(mediaId) ?: return null
        val group = loadGroupedFavorites()?.folders?.firstOrNull { it.folder.id == folderId } ?: return null
        return favoriteFolderItem(group.folder, group.stations.size)
    }

    private fun favoriteFolderItem(folder: FavoriteFolder, stationCount: Int): MediaItem =
        browsableItem(
            id = FavoriteFolderBrowse.folderMediaId(folder.id),
            title = "📁 ${sanitizeAutoDisplayText(folder.name)} ($stationCount)",
        )

    private suspend fun loadRecentsResult(): Result<List<Station>> = withContext(Dispatchers.IO) {
        runCatching { recentRepository.getRecentStations(limit = MAX_CHILDREN).first() }
    }

    private suspend fun loadRecents(): List<Station> = loadRecentsResult().getOrDefault(emptyList())

    private suspend fun loadQuickAccess(): List<Station> {
        return (loadFavorites() + loadRecents())
            .distinctBy { it.uuid }
            .take(MAX_CHILDREN)
    }

    private suspend fun loadPodcastsResult(): Result<List<Podcast>> = withContext(Dispatchers.IO) {
        runCatching { podcastRepository.getPodcasts() }
    }

    private suspend fun loadInProgressEpisodes(): List<Episode> = withContext(Dispatchers.IO) {
        runCatching { podcastRepository.getInProgressEpisodes(MAX_CHILDREN) }.getOrDefault(emptyList())
    }

    /** "Podcasts": "Continue listening" (if any) and the followed podcasts. */
    private suspend fun buildPodcastsChildren(): List<MediaItem> {
        val podcasts = loadPodcastsResult().getOrDefault(emptyList())
        val inProgress = PodcastBrowse.continueEpisodes(loadInProgressEpisodes(), MAX_CHILDREN)
        val entries = PodcastBrowse.podcastsEntries(podcasts, inProgress, MAX_CHILDREN, hasQueue = loadUpNext().isNotEmpty())
        if (entries.isEmpty()) {
            return listOf(infoItem("info:no-podcasts:${SystemClock.elapsedRealtime()}", getString(R.string.auto_podcast_no_episodes)))
        }
        return entries.map { entry ->
            when (entry) {
                PodcastBrowse.Entry.ContinueListening ->
                    browsableItem(PodcastBrowse.CONTINUE_ID, getString(R.string.auto_podcasts_continue))
                PodcastBrowse.Entry.UpNext ->
                    browsableItem(PodcastBrowse.QUEUE_ID, getString(R.string.auto_podcasts_up_next))
                is PodcastBrowse.Entry.Show -> podcastItem(entry.podcast)
            }
        }
    }

    private suspend fun buildContinueEpisodesChildren(): List<MediaItem> {
        val episodes = PodcastBrowse.continueEpisodes(loadInProgressEpisodes(), MAX_CHILDREN)
        return episodeChildren(episodes, podcastTitles = podcastTitles())
    }

    private suspend fun loadUpNext(): List<QueuedEpisode> = withContext(Dispatchers.IO) {
        runCatching { episodeQueue.episodes.first() }.getOrDefault(emptyList())
    }

    /** In the order they will play; tapping one plays it now and leaves the others in the list. */
    private suspend fun buildUpNextChildren(): List<MediaItem> {
        val queued = loadUpNext()
        return episodeChildren(
            PodcastBrowse.episodes(queued.map { it.episode }, MAX_CHILDREN),
            podcastTitles = queued.associate { it.episode.podcastId to it.podcastTitle },
        )
    }

    private suspend fun buildPodcastEpisodesChildren(podcastId: Long): List<MediaItem> {
        val episodes = withContext(Dispatchers.IO) {
            runCatching { podcastRepository.getLatestEpisodes(podcastId, MAX_CHILDREN) }.getOrDefault(emptyList())
        }
        val title = withContext(Dispatchers.IO) { runCatching { podcastRepository.getPodcast(podcastId)?.title }.getOrNull() }
        return episodeChildren(PodcastBrowse.episodes(episodes, MAX_CHILDREN), podcastTitles = mapOf(podcastId to title))
    }

    private suspend fun podcastTitles(): Map<Long, String?> =
        loadPodcastsResult().getOrDefault(emptyList()).associate { it.id to it.title }

    private fun episodeChildren(episodes: List<Episode>, podcastTitles: Map<Long, String?>): List<MediaItem> {
        if (episodes.isEmpty()) {
            return listOf(infoItem("info:no-episodes:${SystemClock.elapsedRealtime()}", getString(R.string.auto_podcast_no_episodes)))
        }
        return episodes.map { episodeItem(it, podcastTitles[it.podcastId]) }
    }

    private suspend fun resolvePodcastItem(mediaId: String): MediaItem? {
        if (mediaId == PodcastBrowse.PODCASTS_ID) return browsableItem(mediaId, getString(R.string.auto_podcasts))
        if (mediaId == PodcastBrowse.CONTINUE_ID) return browsableItem(mediaId, getString(R.string.auto_podcasts_continue))
        if (mediaId == PodcastBrowse.QUEUE_ID) return browsableItem(mediaId, getString(R.string.auto_podcasts_up_next))
        PodcastBrowse.parsePodcastId(mediaId)?.let { podcastId ->
            val podcast = withContext(Dispatchers.IO) { runCatching { podcastRepository.getPodcast(podcastId) }.getOrNull() }
            return podcast?.let(::podcastItem)
        }
        val episodeId = PodcastBrowse.parseEpisodeId(mediaId) ?: return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val episode = podcastRepository.getEpisode(episodeId) ?: return@runCatching null
                episodeItem(episode, podcastRepository.getPodcast(episode.podcastId)?.title)
            }.getOrNull()
        }
    }

    private fun podcastItem(podcast: Podcast): MediaItem =
        MediaItem.Builder()
            .setMediaId(PodcastBrowse.podcastMediaId(podcast.id))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(sanitizeAutoDisplayText(podcast.title))
                    .setArtist(podcast.author?.let(::sanitizeAutoDisplayText)?.takeIf { it.isNotBlank() })
                    .setArtworkUri(safeArtworkUri(podcast.artworkUrl))
                    .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .build(),
            )
            .build()

    /**
     * Browse item of an episode. Deliberately without a URI: playing it always goes through
     * [prepareEpisodeInSession] (podcast player, local file if downloaded, saved position).
     */
    private fun episodeItem(episode: Episode, podcastTitle: String?, withArtwork: Boolean = true): MediaItem {
        val remainingMinutes = episode.durationMs
            ?.takeIf { it > 0 && episode.positionMs > 0 && !episode.played }
            ?.let { ((it - episode.positionMs).coerceAtLeast(0L) / 60_000L).toInt() }
        val subtitle = remainingMinutes?.let { getString(R.string.auto_podcast_minutes_left, it) }
        return MediaItem.Builder()
            .setMediaId(PodcastBrowse.episodeMediaId(episode.id))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(sanitizeAutoDisplayText(episode.title))
                    .setArtist(podcastTitle?.let(::sanitizeAutoDisplayText)?.takeIf { it.isNotBlank() })
                    .setSubtitle(subtitle)
                    .setArtworkUri(if (withArtwork) safeArtworkUri(episode.artworkUrl) else null)
                    .setDurationMs(episode.durationMs?.takeIf { it > 0 })
                    .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .build(),
            )
            .build()
    }

    /** Feed artwork only over http(s) — same rule as station favicons. */
    private fun safeArtworkUri(url: String?): Uri? =
        url?.trim()
            .takeUnless { it.isNullOrBlank() }
            ?.let(Uri::parse)
            ?.takeIf { it.scheme?.lowercase() in setOf("http", "https") }

    /**
     * The Android Auto browse root: at most [AutoRootLayout.MAX_TABS] browsable tabs and nothing
     * playable — Android Auto asks for browsable root children only (root hint flags) and shows
     * four tabs. Favourites, Quick Access (with "continue" and "surprise me" on top), Discover
     * (genres and top stations) and, with followed podcasts, Podcasts.
     */
    private suspend fun buildRootChildren(): List<MediaItem> =
        AutoRootLayout.tabs(showPodcasts = PodcastBrowse.showInRoot(loadPodcastsResult().getOrDefault(emptyList())))
            .map { tab ->
                when (tab) {
                    AutoRootLayout.Tab.FAVORITES -> browsableItem(FAVORITES_ID, getString(R.string.auto_favorites))
                    AutoRootLayout.Tab.QUICK_ACCESS -> browsableItem(RECENTS_ID, getString(R.string.auto_quick_access))
                    AutoRootLayout.Tab.DISCOVER -> browsableItem(TOP_STATIONS_ID, getString(R.string.auto_discover))
                    AutoRootLayout.Tab.PODCASTS -> browsableItem(PodcastBrowse.PODCASTS_ID, getString(R.string.auto_podcasts))
                }
            }

    /**
     * "Quick Access": a "continue where you left off" tile first (last station or episode, only
     * while nothing plays), a "surprise me" tile, then favourites and recent stations. The tiles
     * use the normal [stationItem]/[episodeItem] path, so tapping them plays like any entry; a
     * station shown as a tile is not listed again below (one entry per media ID).
     */
    private suspend fun buildQuickAccessChildren(): List<MediaItem> {
        val items = mutableListOf<MediaItem>()
        val shown = mutableSetOf<String>()
        if (!playerController.playerState.value.isPlaying && !podcastPlayer.state.value.isPlaying) {
            // Continues what played last: the episode if the podcast player was used last.
            val lastEpisode = (resumeTarget() as? PodcastBrowse.ResumeTarget.EpisodeTarget)?.let { target ->
                withContext(Dispatchers.IO) { runCatching { podcastRepository.getEpisode(target.episodeId) }.getOrNull() }
            }
            if (lastEpisode != null) {
                items += withDisplayTitle(
                    episodeItem(lastEpisode, podcastTitle = null),
                    getString(R.string.auto_continue_listening, sanitizeAutoDisplayText(lastEpisode.title)),
                )
            } else {
                resumeStationFromSettings()?.let { station ->
                    items += withDisplayTitle(
                        stationItem(station),
                        getString(R.string.auto_continue_listening, sanitizeAutoDisplayText(station.name)),
                    )
                    shown += station.uuid
                }
            }
        }
        val quickAccess = loadQuickAccess()
        pickSurpriseStation(quickAccess.filterNot { it.uuid in shown })?.let { station ->
            items += withDisplayTitle(
                stationItem(station),
                getString(R.string.auto_surprise_me, sanitizeAutoDisplayText(station.name)),
            )
            shown += station.uuid
        }
        val rest = quickAccess.filterNot { it.uuid in shown }
        if (items.isEmpty()) return asStationChildren(rest)
        return items + rest.map(::stationItem)
    }

    /** "Discover": the genres folder first, then the top stations (or why they are missing). */
    private suspend fun buildDiscoverChildren(): List<MediaItem> =
        listOf(browsableItem(GENRES_ID, getString(R.string.auto_genres))) +
            asStationChildren(loadTopStationsResult())

    private fun withDisplayTitle(item: MediaItem, title: String): MediaItem {
        return item.buildUpon()
            .setMediaMetadata(item.mediaMetadata.buildUpon().setTitle(title).build())
            .build()
    }

    /** Mirrors tryAutoResumeOnConnect's station reconstruction from settings — kept as a
     *  separate helper since this one is display-only (browse root tile) and must NOT
     *  advance lastAutoResumeAttemptAtMs or trigger playback itself. */
    private fun resumeStationFromSettings(): Station? {
        val settings = settingsState.value
        val streamUrl = settings.lastStationStreamUrl?.trim().takeUnless { it.isNullOrBlank() } ?: return null
        val name = settings.lastStationName?.trim().takeUnless { it.isNullOrBlank() }
            ?: getString(R.string.auto_last_station)
        return Station(
            uuid = settings.lastStationUuid?.trim().takeUnless { it.isNullOrBlank() } ?: streamUrl,
            name = name,
            streamUrl = streamUrl,
            faviconUrl = settings.lastStationFaviconUrl,
            country = settings.lastStationCountry,
            isCustom = true,
        )
    }

    /** Random pick from Quick Access (favorites + recents) — deliberately NOT top stations
     *  or a fresh network call, so the list renders fast. Excludes the currently playing
     *  station so it doesn't suggest what's already on, mirroring
     *  HomeViewModel.playRandomStation's phone-side pool logic. */
    private fun pickSurpriseStation(pool: List<Station>): Station? {
        val currentUuid = playerController.playerState.value.currentStation?.uuid
        // No fallback to the playing station: suggesting what is already on is no surprise.
        val candidates = pool.filter { it.streamUrl.isNotBlank() && it.uuid != currentUuid }
        if (candidates.isEmpty()) return null
        return candidates.random()
    }

    private suspend fun searchStations(query: String): List<Station> {
        val needle = sanitizeSearchQuery(query)
        if (needle.isBlank()) return emptyList()
        val quickAccess = loadQuickAccess()
        // Spoken spellings first ("eins live" → 1LIVE, "swr drei" → SWR3), then substring hits.
        val localMatches = rankByStationName(quickAccess, needle) + rankStationsByQuery(quickAccess, needle)
        val remote = withContext(Dispatchers.IO) {
            runCatching {
                withTimeoutOrNull(SEARCH_REMOTE_TIMEOUT_MS) {
                    stationRepository.searchStations(needle).first()
                }.orEmpty()
            }
                .getOrDefault(emptyList())
        }
        val remoteMatches = rankStationsByQuery(remote, needle)
        return (localMatches + remoteMatches)
            .distinctBy { it.uuid }
            .take(MAX_SEARCH_RESULTS)
    }

    private fun rankByStationName(stations: List<Station>, query: String): List<Station> {
        val analyzedQuery = StationNameNormalizer.analyze(query)
        return stations
            .filter { it.streamUrl.isNotBlank() }
            .map { station -> station to StationNameMatcher.score(analyzedQuery, StationNameNormalizer.analyze(station.name)) }
            .filter { (_, score) -> score >= VoiceStationRanker.LOCAL_MIN_SCORE }
            .sortedByDescending { (_, score) -> score }
            .map { (station, _) -> station }
    }

    private fun rankStationsByQuery(stations: List<Station>, query: String): List<Station> {
        val normalizedQuery = normalizeForMatch(query)
        val queryTokens = normalizedQuery.split(" ").filter { it.isNotBlank() }
        return stations
            .asSequence()
            .filter { it.streamUrl.isNotBlank() }
            .map { station ->
                val name = normalizeForMatch(station.name)
                val country = normalizeForMatch(station.country.orEmpty())
                val tags = normalizeForMatch(station.tags.joinToString(" "))
                val haystack = listOf(name, country, tags)
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                val score = when {
                    name == normalizedQuery -> 0
                    name.startsWith(normalizedQuery) -> 1
                    name.contains(normalizedQuery) -> 2
                    queryTokens.isNotEmpty() && queryTokens.all { token -> haystack.contains(token) } -> 3
                    queryTokens.isNotEmpty() && queryTokens.any { token -> name.contains(token) } -> 4
                    haystack.contains(normalizedQuery) -> 5
                    else -> 99
                }
                station to score
            }
            .filter { (_, score) -> score < 99 }
            .sortedWith(compareBy<Pair<Station, Int>> { it.second }.thenBy { it.first.name })
            .map { it.first }
            .toList()
    }

    private fun normalizeForMatch(value: String): String {
        return Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace("\\p{Mn}+".toRegex(), "")
            .replace("\u00E4", "ae", ignoreCase = true)
            .replace("\u00F6", "oe", ignoreCase = true)
            .replace("\u00FC", "ue", ignoreCase = true)
            .replace("\u00DF", "ss", ignoreCase = true)
            .lowercase(Locale.ROOT)
            .replace("[^a-z0-9]+".toRegex(), " ")
            .trim()
    }

    private fun sanitizeSearchQuery(value: String): String {
        return value
            .replace("\u201E", "\"")
            .replace("\u201C", "\"")
            .trim()
            .trim('"', '\'', '\u201E', '\u201C', '\u201A', '\u2018', '\u2019', '\u00AB', '\u00BB')
            .trim()
    }

    private suspend fun resolveStation(
        mediaId: String?,
        mediaUri: String? = null,
    ): Station? {
        val stationUuid = mediaId
            ?.removePrefix(STATION_PREFIX)
            ?.trim()
            .takeUnless { it.isNullOrBlank() }
        stationUuid?.let(stationCache::get)?.let { return it }
        mediaId?.let(stationCache::get)?.let { return it }
        mediaUri?.let(stationCache::get)?.let { return it }

        val allCandidates = loadFavorites() + loadRecents()
        return allCandidates.firstOrNull { station ->
            (stationUuid != null && station.uuid == stationUuid) ||
                (!mediaId.isNullOrBlank() && station.uuid == mediaId) ||
                (!mediaUri.isNullOrBlank() && station.streamUrl == mediaUri)
        }
    }

    private fun resolveBrowsableItem(mediaId: String): MediaItem? {
        return when (mediaId) {
            ROOT_ID -> browsableItem(ROOT_ID, getString(R.string.auto_root_title))
            FAVORITES_ID -> browsableItem(FAVORITES_ID, getString(R.string.auto_favorites))
            RECENTS_ID -> browsableItem(RECENTS_ID, getString(R.string.auto_quick_access))
            TOP_STATIONS_ID -> browsableItem(TOP_STATIONS_ID, getString(R.string.auto_discover))
            GENRES_ID -> browsableItem(GENRES_ID, getString(R.string.auto_genres))
            else -> mediaId
                .removePrefix(GENRE_PREFIX)
                .takeIf { mediaId.startsWith(GENRE_PREFIX) && it.isNotBlank() }
                ?.let { genre -> browsableItem(mediaId, genre) }
        }
    }

    private suspend fun resolvePlayableItem(
        mediaId: String?,
        mediaUri: String? = null,
    ): MediaItem? {
        val station = resolveStation(mediaId = mediaId, mediaUri = mediaUri) ?: return null
        return stationItem(station)
    }

    private suspend fun resolveOrCreateStation(item: MediaItem): Station? {
        val mediaUri = item.localConfiguration?.uri?.toString()
            ?: item.requestMetadata.mediaUri?.toString()
        val resolved = resolveStation(mediaId = item.mediaId, mediaUri = mediaUri)
        if (resolved != null) return resolved

        if (mediaUri.isNullOrBlank()) return null

        // Security: only allow http/https URIs to prevent playing local file:// or
        // content:// URIs that a rogue controller could inject via MediaItem.
        val scheme = Uri.parse(mediaUri).scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            Log.w(LOG_TAG, "resolveOrCreateStation: rejected non-http URI scheme '$scheme'")
            return null
        }

        val fallbackUuid = item.mediaId
            .removePrefix(STATION_PREFIX)
            .trim()
            .takeUnless { it.isNullOrBlank() }
            ?: mediaUri
        val fallbackTitle = item.mediaMetadata.title?.toString()?.trim()
            .takeUnless { it.isNullOrBlank() }
            ?: getString(R.string.auto_live_stream)
        val fallbackArtwork = item.mediaMetadata.artworkUri?.toString()
            ?.trim()
            .takeUnless { it.isNullOrBlank() }

        return Station(
            uuid = fallbackUuid,
            name = fallbackTitle,
            streamUrl = mediaUri,
            faviconUrl = fallbackArtwork,
            isCustom = true,
        )
    }

    private fun stationItem(station: Station): MediaItem {
        stationCache[station.uuid] = station
        stationCache["$STATION_PREFIX${station.uuid}"] = station
        stationCache[station.streamUrl] = station

        // Security: faviconUrl comes from the same community-editable Radio Browser API
        // field (or, for fallback stations, from a controller-supplied MediaItem — see
        // resolveOrCreateStation) as streamUrl, so it needs the same http/https-only guard
        // to prevent a file:// or content:// URI from being handed to the car's media
        // notification / image loader.
        val artworkUri = station.faviconUrl
            ?.trim()
            .takeUnless { it.isNullOrBlank() }
            ?.takeUnless(SuggestionPolicy::isHiddenLogo)
            ?.let(Uri::parse)
            ?.takeIf { it.scheme?.lowercase() in setOf("http", "https") }

        return MediaItem.Builder()
            .setMediaId("$STATION_PREFIX${station.uuid}")
            .setUri(station.streamUrl)
            .setRequestMetadata(
                RequestMetadata.Builder()
                    .setMediaUri(Uri.parse(station.streamUrl))
                    .build(),
            )
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(sanitizeAutoDisplayText(station.name))
                    .setArtist(buildStationArtist(station))
                    .setSubtitle(buildStationSubtitle(station))
                    .setArtworkUri(artworkUri)
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .build(),
            )
            .build()
    }

    private fun buildStationSubtitle(station: Station): String? {
        val bitrate = station.bitrate?.takeIf { it > 0 }?.let { "${it} kbps" }
        val codec = station.codec?.trim()?.uppercase(Locale.ROOT).takeUnless { it.isNullOrBlank() }
        val language = sanitizeAutoDisplayText(station.language).takeUnless { it.isBlank() }
        val parts = listOfNotNull(bitrate, codec, language)
        return parts.joinToString(" • ").takeIf { it.isNotBlank() }
    }

    private fun buildStationArtist(station: Station): String? {
        val country = sanitizeAutoDisplayText(station.country).takeUnless { it.isBlank() }
        return country?.takeIf { it.isNotBlank() }
    }

    private fun sanitizeAutoDisplayText(value: String?): String {
        if (value.isNullOrBlank()) return ""
        return value
            .trim()
            .replace("â€ž", "\"")
            .replace("â€œ", "\"")
            .replace("â€\u009c", "\"")
            .replace("â€\u009d", "\"")
            .replace("â€™", "'")
            .replace("â€˜", "'")
            .replace("â€“", "-")
            .replace("â€”", "-")
            .replace("â€¢", "•")
            .replace("Ã¤", "ä", ignoreCase = true)
            .replace("Ã¶", "ö", ignoreCase = true)
            .replace("Ã¼", "ü", ignoreCase = true)
            .replace("Ã„", "Ä")
            .replace("Ã–", "Ö")
            .replace("Ãœ", "Ü")
            .replace("ÃŸ", "ß")
            .trim()
            .trim('"', '\'', '„', '“', '”', '‚', '‘', '’', '«', '»', '€')
            .replace("\\s+".toRegex(), " ")
            .trim()
    }

    private fun browsableItem(id: String, title: String): MediaItem {
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .build(),
            )
            .build()
    }

    private fun asStationChildren(stations: List<Station>): List<MediaItem> {
        if (stations.isEmpty()) {
            return listOf(
                infoItem(
                    id = "info:empty:${SystemClock.elapsedRealtime()}",
                    title = getString(R.string.auto_no_stations_available),
                ),
            )
        }
        return stations.map(::stationItem)
    }

    /**
     * Distinguishes "genuinely empty" from "failed to load" — a `runCatching` failure
     * (typically the network call inside a repository) gets its own "check connection"
     * message instead of collapsing into the same "no stations available" a truly empty
     * catalog would show. Matters most in a car on flaky cellular, where the two look
     * identical to the driver otherwise but mean very different things.
     */
    private fun asStationChildren(result: Result<List<Station>>): List<MediaItem> {
        val stations = result.getOrNull()
        // The repository reports a failed fetch as an empty list: offline, that is a
        // connection problem and not an empty directory.
        if (stations == null || (stations.isEmpty() && !hasInternet())) {
            return listOf(
                infoItem(
                    id = "info:network-error:${SystemClock.elapsedRealtime()}",
                    title = getString(R.string.auto_network_error),
                ),
            )
        }
        return asStationChildren(stations)
    }

    private fun asGenreChildren(genres: List<Genre>): List<MediaItem> {
        if (genres.isEmpty()) {
            return listOf(
                infoItem(
                    id = "info:empty-genres:${SystemClock.elapsedRealtime()}",
                    title = getString(R.string.auto_no_genres_available),
                ),
            )
        }
        return genres.map { genre ->
            val tag = genre.name.trim()
            val id = "$GENRE_PREFIX$tag"
            browsableItem(id = id, title = "${genre.name} (${genre.stationCount})")
        }
    }

    private fun asGenreChildren(result: Result<List<Genre>>): List<MediaItem> {
        val genres = result.getOrNull()
        if (genres == null || (genres.isEmpty() && !hasInternet())) {
            return listOf(
                infoItem(
                    id = "info:network-error:${SystemClock.elapsedRealtime()}",
                    title = getString(R.string.auto_network_error),
                ),
            )
        }
        return asGenreChildren(genres)
    }

    private fun hasInternet(): Boolean = runCatching {
        val connectivity = getSystemService(android.net.ConnectivityManager::class.java)
        connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }.getOrDefault(true)

    private fun infoItem(id: String, title: String): MediaItem {
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(false)
                    .setIsPlayable(false)
                    .build(),
            )
            .build()
    }

    private fun <T> paginate(items: List<T>, page: Int, pageSize: Int): List<T> {
        if (pageSize <= 0 || page < 0) return items
        val from = page * pageSize
        if (from >= items.size) return emptyList()
        val to = kotlin.math.min(from + pageSize, items.size)
        return items.subList(from, to)
    }

    /** The car's queue, or (station started on the phone) the favourites or Quick Access. */
    private fun skipToAdjacentStation(step: Int) {
        if (!playAdjacentFromCurrentQueue(step)) serviceScope.launch { playAdjacentStation(step) }
    }

    /** Next/previous key: the step, and whether this is the press (not a repeat or the release). */
    private fun adjacentKeyStep(intent: android.content.Intent): Pair<Int, Boolean>? {
        val event = androidx.core.content.IntentCompat.getParcelableExtra(
            intent,
            android.content.Intent.EXTRA_KEY_EVENT,
            android.view.KeyEvent::class.java,
        ) ?: return null
        val step = when (event.keyCode) {
            android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> +1
            android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> -1
            else -> return null
        }
        return step to (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0)
    }

    private fun playAdjacentFromCurrentQueue(step: Int): Boolean {
        val current = playerController.playerState.value.currentStation ?: return false
        val queue = currentAutoQueue
            .takeIf { candidates ->
                candidates.size > 1 && candidates.any { it.matches(current) }
            }
            ?: return false
        return playAdjacentFromQueue(queue, current, step)
    }

    private suspend fun playAdjacentStation(step: Int): Boolean {
        val current = playerController.playerState.value.currentStation ?: return false
        val queue = currentAutoQueue
            .takeIf { candidates ->
                candidates.size > 1 && candidates.any { it.matches(current) }
            }
            ?: loadFavorites().takeIf { favorites ->
                favorites.size > 1 && favorites.any { it.matches(current) }
            }
            ?: loadQuickAccess().takeIf { quickAccess ->
                quickAccess.size > 1 && quickAccess.any { it.matches(current) }
            }
            ?: return false
        return playAdjacentFromQueue(queue, current, step)
    }

    /**
     * The list previous/next steps through for [station] — same choice as
     * [playAdjacentStation]: in the car the active Auto queue first, on the phone the
     * favourites first (the app's own skip buttons step through them), then Quick Access.
     */
    private suspend fun neighborQueueFor(station: Station): List<Station> {
        val autoQueue = currentAutoQueue.takeIf { queue -> queue.size > 1 && queue.any { it.matches(station) } }
        if (automotiveSessionActive && autoQueue != null) return autoQueue
        loadFavorites().takeIf { favorites -> favorites.size > 1 && favorites.any { it.matches(station) } }
            ?.let { return it }
        if (autoQueue != null) return autoQueue
        return loadQuickAccess().takeIf { quickAccess -> quickAccess.size > 1 && quickAccess.any { it.matches(station) } }
            .orEmpty()
    }

    private fun playAdjacentFromQueue(
        queue: List<Station>,
        current: Station,
        step: Int,
    ): Boolean {
        val currentIndex = queue.indexOfFirst { candidate ->
            candidate.matches(current)
        }
        if (currentIndex == -1) return false
        val targetIndex = (currentIndex + step).mod(queue.size)
        val target = queue[targetIndex]
        startStationPlayback(target)
        return true
    }

    private fun Station.matches(other: Station): Boolean {
        return uuid == other.uuid || streamUrl == other.streamUrl
    }

    /**
     * Trusted controller packages that are allowed to bind to this MediaLibraryService.
     * Includes Android Auto, Google Assistant, Google Play, and media notification systems.
     * Any app not in this list or matching our own package will be rejected in [onConnect].
     */
    private fun isTrustedController(packageName: String): Boolean {
        return packageName in TRUSTED_CONTROLLER_PACKAGES || packageName == testControllerPackage
    }

    // Emulator test client (empty in every regular build, see auto_test_controller_package).
    private val testControllerPackage: String? by lazy {
        runCatching { getString(R.string.auto_test_controller_package) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private companion object {
        const val LOG_TAG = "RadioWaveAuto"

        /** Channel/notification IDs for the Media3 DefaultMediaNotificationProvider. */
        const val NOTIFICATION_CHANNEL_ID = "radiowave_playback_foreground"
        const val NOTIFICATION_ID = 42

        /** Controllers that should switch the player into automotive (low-load) mode. */
        val AUTOMOTIVE_CONTROLLER_PACKAGES = setOf(
            "com.google.android.projection.gearhead",
            "com.google.android.apps.automotive.media",
        )

        /** Packages allowed to bind to our exported MediaLibraryService. */
        val TRUSTED_CONTROLLER_PACKAGES = setOf(
            "com.google.android.projection.gearhead",   // Android Auto
            "com.google.android.googlequicksearchbox",  // Google Assistant
            "com.google.android.apps.automotive.media", // Automotive OS
            "com.google.android.mediahome.castmanager", // Cast
            "com.google.android.music",                 // Google Play Music (legacy)
            "com.google.android.youtube.music",         // YTM (shares session protocol)
            "android",                                  // System media session manager
            "com.android.bluetooth",                    // Bluetooth media controls
            "com.android.systemui",                     // Media notification controls
        )
        const val AUTO_RESUME_VERIFY_DELAY_MS = 1800L
        const val AUTO_RESUME_CONNECT_COOLDOWN_MS = 3500L
        /** See onDisconnected/tryAutoResumeOnConnect: minimum time after a disconnect-
         *  triggered pause before a reconnect is allowed to auto-resume playback, so a
         *  same-teardown reconnect blip can't immediately resume on the phone speaker. */
        const val DISCONNECT_RESUME_GUARD_MS = 2500L
        const val AUTO_RESUME_MAX_ATTEMPTS = 3
        const val OTHER_START_STEP_INTERVAL_MS = 60_000L
        /** Upper bound for holding Media3's play request while the resumed station starts. */
        const val RESUMPTION_START_WAIT_MS = 8_000L
        /** How long a media-button cold start may take before the service leaves the
         *  foreground again (covers RESUMPTION_START_WAIT_MS plus Media3's own handling). */
        const val MEDIA_BUTTON_START_WINDOW_MS = 15_000L
        const val DANGLING_PLAY_CLEAR_DELAY_MS = 500L
        /** Without playback, before changed buttons are sent (see MediaButtonsGate). */
        const val MEDIA_BUTTONS_SETTLE_MS = 500L
        /** One episode start per media key: both cold-start paths may fire within this time. */
        const val EPISODE_START_GATE_MS = 10_000L
        const val SEARCH_REMOTE_TIMEOUT_MS = 3500L
        /** Directory lists (top stations, genres) in the browse tree, see withBrowseTimeout. */
        const val BROWSE_REMOTE_TIMEOUT_MS = 7_000L
        /** Upper bound for any browse/search answer to Android Auto (its own limit is 10 s). */
        const val LIBRARY_CALL_TIMEOUT_MS = 9_000L
        const val MAX_SEARCH_RESULTS = 20
        const val ROOT_ID = "root"
        const val FAVORITES_ID = "favorites"
        const val RECENTS_ID = "recents"
        const val TOP_STATIONS_ID = "top_stations"
        const val GENRES_ID = "genres"
        const val GENRE_PREFIX = "genre:"
        const val STATION_PREFIX = "station:"
        const val MAX_CHILDREN = 50
        const val MAX_GENRES = 40
        const val CUSTOM_ACTION_PREVIOUS = MediaButtons.ACTION_PREVIOUS
        const val CUSTOM_ACTION_NEXT = MediaButtons.ACTION_NEXT

        const val CUSTOM_ACTION_SKIP_BACK = "de.darksoon.radiowave.auto.action.SKIP_BACK"
        const val CUSTOM_ACTION_SKIP_FORWARD = "de.darksoon.radiowave.auto.action.SKIP_FORWARD"

        val CUSTOM_COMMAND_SKIP_BACK = SessionCommand(CUSTOM_ACTION_SKIP_BACK, Bundle.EMPTY)
        const val CUSTOM_ACTION_NEXT_EPISODE = "de.darksoon.radiowave.auto.action.NEXT_EPISODE"
        val CUSTOM_COMMAND_NEXT_EPISODE = SessionCommand(CUSTOM_ACTION_NEXT_EPISODE, Bundle.EMPTY)
        val CUSTOM_COMMAND_SKIP_FORWARD = SessionCommand(CUSTOM_ACTION_SKIP_FORWARD, Bundle.EMPTY)
    }

    private fun logInfo(message: String) {
        if (isDebuggable) Log.i(LOG_TAG, message)
    }

    private fun buildAutoSessionExtras(): Bundle {
        return Bundle().apply {
            putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV, true)
            putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT, true)
        }
    }

    /** Small projection of the notification-button flags so we can distinctUntilChanged them. */
    private data class NotificationButtonFlags(
        val playPause: Boolean,
        val stop: Boolean,
        val previous: Boolean,
        val next: Boolean,
        val saveSong: Boolean,
    )

    /** True if [controller] belongs to an Android Auto / Automotive package. */
    private fun isAutomotiveController(controller: MediaSession.ControllerInfo): Boolean {
        return controller.packageName in AUTOMOTIVE_CONTROLLER_PACKAGES || controller.packageName == testControllerPackage
    }

    /**
     * Pick the button layout for [controller] — Auto controllers get the existing
     * custom prev/next commands; phone controllers get the four toggleable buttons
     * driven by [AppSettingsState.notificationShowPlayPause] etc.
     */
    private fun mediaButtonsFor(
        controller: MediaSession.ControllerInfo,
        settings: de.darksoon.radiowave.core.data.repository.AppSettingsState,
    ): List<CommandButton> {
        // An episode gets back 15 s / forward 30 s everywhere (car, notification, lock screen).
        if (podcastPresented) return buildPodcastMediaButtons()
        // Note: Play/Pause and Stop are rendered automatically by the Media3
        // notification provider based on the player's available commands; toggling
        // visibility for them maps to enabling/disabling those commands at the
        // notification layer. We currently keep them always enabled — exposing them
        // through Media3 requires custom commands which would change behaviour for
        // Android Auto. (Full per-button toggle for play/pause + stop is tracked as a
        // follow-up.)
        return MediaButtons.radio(
            context = this,
            settings = settings,
            // Also for the notification's controller: the car shows that one's buttons.
            inCar = automotiveSessionActive || isAutomotiveController(controller),
            bookmark = songBookmark,
        )
    }

    private fun buildPodcastMediaButtons(): List<CommandButton> = listOfNotNull(
        CommandButton.Builder(CommandButton.ICON_SKIP_BACK_15)
            .setSessionCommand(CUSTOM_COMMAND_SKIP_BACK)
            .setDisplayName(getString(R.string.auto_podcast_skip_back))
            .setEnabled(true)
            .setSlots(CommandButton.SLOT_BACK)
            .build(),
        CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_30)
            .setSessionCommand(CUSTOM_COMMAND_SKIP_FORWARD)
            .setDisplayName(getString(R.string.auto_podcast_skip_forward))
            .setEnabled(true)
            .setSlots(CommandButton.SLOT_FORWARD)
            .build(),
        if (episodeUpNext) {
            CommandButton.Builder(CommandButton.ICON_NEXT)
                .setSessionCommand(CUSTOM_COMMAND_NEXT_EPISODE)
                .setDisplayName(getString(R.string.auto_podcast_next_episode))
                .setEnabled(true)
                .setSlots(CommandButton.SLOT_FORWARD_SECONDARY, CommandButton.SLOT_OVERFLOW)
                .build()
        } else {
            null
        },
    )

    private fun <K, V> boundedCache(maxSize: Int): MutableMap<K, V> =
        java.util.Collections.synchronizedMap(
            object : LinkedHashMap<K, V>(16, 0.75f, false) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>): Boolean = size > maxSize
            },
        )

    private fun refreshConnectedAutoControllers() {
        val session = mediaLibrarySession ?: return
        val extras = buildAutoSessionExtras()
        val settings = settingsState.value
        session.connectedControllers.forEach { controller ->
            session.setSessionExtras(controller, extras)
            // Per-controller layout: automotive controllers get the fixed prev/next AA
            // layout; phone/system controllers must keep the user's notificationShow*
            // preferences rather than being overwritten with the AA layout.
            session.setMediaButtonPreferences(controller, mediaButtonsFor(controller, settings))
        }
    }

    /** Active or incoming call (or VoIP) — never start the radio on top of it. */
    private fun isCallActive(): Boolean {
        val audioManager = getSystemService(AudioManager::class.java)
        return audioManager?.mode in setOf(
            AudioManager.MODE_IN_CALL,
            AudioManager.MODE_IN_COMMUNICATION,
            AudioManager.MODE_RINGTONE,
        )
    }

    /** Station for playback resumption: last played → first favorite → first recent. */
    private suspend fun resumptionStation(): Station? {
        val last = resumeStationFromSettings()
        // Skip the DB reads in the common case (a usable last station exists).
        if (last != null && PlaybackResumption.isResumableStreamUrl(last.streamUrl)) return last
        return PlaybackResumption.pickStation(
            lastStation = last,
            favorites = loadFavorites(),
            recents = loadRecents(),
        )
    }

    /**
     * Metadata-only item for the System UI resumption card (`isForPlayback == false`, e.g.
     * right after boot). No artwork: the favicon is a remote URL and the network may not be
     * up yet — Media3 recommends local artwork only here.
     */
    private fun resumptionPreviewItem(station: Station): MediaItem {
        val item = stationItem(station)
        return item.buildUpon()
            .setMediaMetadata(
                item.mediaMetadata.buildUpon()
                    .setArtworkUri(null)
                    .setArtworkData(null, null)
                    .build(),
            )
            .build()
    }

    private fun tryAutoResumeOnConnect() {
        val now = SystemClock.elapsedRealtime()
        // Don't auto-resume if we JUST paused because the user disconnected — see
        // onDisconnected. Checked separately from the cooldown below because that
        // cooldown is keyed off the last successful connect, which after any real
        // drive is already stale/expired by the time of a genuine disconnect, so it
        // provides no protection against a same-teardown reconnect blip on its own.
        //
        // Known tradeoff: this also delays the legitimate "brief AA/BT drop while
        // still driving, reconnects a second later" case by up to
        // DISCONNECT_RESUME_GUARD_MS — that path goes through the exact same
        // onDisconnected -> onPostConnect sequence as a real teardown, and nothing
        // here can currently tell the two apart. This is a real, disclosed regression
        // versus the previous (broken) fix's promise of an instant reconnect-resume,
        // accepted because a ~2.5s delayed resume is a far smaller annoyance than
        // playback continuing on the phone speaker after the user has actually left
        // the car — which is this bug's fourth reported occurrence. A more precise
        // fix would use a debounced OS-level signal for "genuinely connected to a
        // car" (e.g. androidx.car.app's CarConnection) instead of inferring it from
        // raw MediaSession controller churn, but that needs a new dependency and
        // real head-unit testing to verify before shipping — tracked in ROADMAP.md
        // rather than guessed at here without hardware to validate it against.
        if (now - lastDisconnectPauseAtMs < DISCONNECT_RESUME_GUARD_MS) return
        if (now - lastAutoResumeAttemptAtMs < AUTO_RESUME_CONNECT_COOLDOWN_MS) return
        lastAutoResumeAttemptAtMs = now

        val settings = settingsState.value
        if (!settings.autoPlayOnAndroidAutoConnect) return
        // Also while something is only just starting (a tap on the phone, the alarm).
        if (isAnythingStartingOrPlaying() || isExternalStartPending()) return

        // Don't auto-resume during an active or incoming call — the audio focus handoff
        // after the call/ringtone ends would otherwise cause the radio to start unexpectedly.
        if (isCallActive()) return

        // The podcast player was used last: continue the episode instead of the radio.
        if (playbackCoordinator.lastSource() == PlaybackSource.PODCAST) {
            serviceScope.launch {
                when (val target = resumeTarget()) {
                    is PodcastBrowse.ResumeTarget.EpisodeTarget -> {
                        if (!automotiveSessionActive || isAnythingStartingOrPlaying() || isCallActive()) return@launch
                        logInfo("Auto connect: resuming episode ${target.episodeId}")
                        playEpisodeInSession(target.episodeId)
                    }
                    PodcastBrowse.ResumeTarget.Radio -> resumeLastStationOnConnect(settings)
                }
            }
            return
        }
        resumeLastStationOnConnect(settings)
    }

    private fun resumeLastStationOnConnect(settings: de.darksoon.radiowave.core.data.repository.AppSettingsState) {
        val streamUrl = settings.lastStationStreamUrl
            ?.trim()
            .takeUnless { it.isNullOrBlank() }
            ?: return
        val name = settings.lastStationName
            ?.trim()
            .takeUnless { it.isNullOrBlank() }
            ?: getString(R.string.auto_last_station)
        val station = Station(
            uuid = settings.lastStationUuid
                ?.trim()
                .takeUnless { it.isNullOrBlank() }
                ?: streamUrl,
            name = name,
            streamUrl = streamUrl,
            faviconUrl = settings.lastStationFaviconUrl,
            country = settings.lastStationCountry,
            isCustom = true,
        )
        startStationPlayback(station)
    }
}

/**
 * Signals Media3 that playback resumption was handled (or deliberately refused) by the
 * service itself — see [RadioWaveAutoService]'s `onPlaybackResumption`. Not an error.
 */
internal class PlaybackStartedByServiceException(message: String) : Exception(message)

internal class VoiceSearchNotFoundException(message: String) : Exception(message)
